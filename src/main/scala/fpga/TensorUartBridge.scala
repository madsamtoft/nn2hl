package fpga

import chisel3._
import chisel3.util._
import interfaces._

/** Packs row-major bytes into packets, including a partial final packet. */
class BytesToTensor(inputElements: Int, parallelism: Int) extends Module {
  require(inputElements > 0 && parallelism > 0)
  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(UInt(8.W)))
    val out = new TensorStreamPort(parallelism, 8)
  })

  private val values = RegInit(VecInit(Seq.fill(parallelism)(0.S(8.W))))
  private val mask = RegInit(VecInit(Seq.fill(parallelism)(false.B)))
  private val lane = RegInit(0.U(math.max(1, log2Ceil(parallelism)).W))
  private val element = RegInit(0.U(math.max(1, log2Ceil(inputElements)).W))
  private val valid = RegInit(false.B)
  private val last = RegInit(false.B)

  io.in.ready := !valid
  io.out.valid := valid
  io.out.bits.laneValid := mask
  io.out.bits.last := last
  for (i <- 0 until parallelism) { io.out.bits.data(i) := Mux(mask(i), values(i), 0.S) }

  when(io.out.fire) { valid := false.B }
  when(io.in.fire) {
    values(lane) := io.in.bits.asSInt
    val finalElement = element === (inputElements - 1).U
    when(lane === (parallelism - 1).U || finalElement) {
      for (i <- 0 until parallelism) { mask(i) := i.U <= lane }
      last := finalElement
      valid := true.B
      lane := 0.U
    }.otherwise { lane := lane + 1.U }
    element := Mux(finalElement, 0.U, element + 1.U)
  }
}

/** Serializes contiguous valid lanes, preserving int8 two's-complement bits. */
class TensorToBytes(parallelism: Int) extends Module {
  require(parallelism > 0)
  val io = IO(new Bundle {
    val in = Flipped(new TensorStreamPort(parallelism, 8))
    val out = new StreamPort(new TensorUartByte)
  })

  // The lane mask is consumed as a count at acceptance; it need not be retained.
  private val savedData = Reg(Vec(parallelism, SInt(8.W)))
  private val savedLast = Reg(Bool())
  private val valid = RegInit(false.B)
  private val lane = RegInit(0.U(math.max(1, log2Ceil(parallelism)).W))
  private val remaining = RegInit(0.U(math.max(1, log2Ceil(parallelism + 1)).W))

  io.in.ready := !valid
  io.out.valid := valid
  io.out.bits.data := savedData(lane).asUInt
  io.out.bits.last := savedLast && remaining === 1.U

  when(io.in.fire) {
    savedData := io.in.bits.data
    savedLast := io.in.bits.last
    remaining := PopCount(io.in.bits.laneValid)
    lane := 0.U
    valid := true.B
  }
  when(io.out.fire) {
    remaining := remaining - 1.U
    when(remaining === 1.U) { valid := false.B }.otherwise { lane := lane + 1.U }
  }
}

/** Fixed-length request/response transport with only byte/packet-sized buffering.
  * ModelExecutor owns the full input and output tensors. The host sends one input
  * tensor and waits for the entire UART response before beginning another.
  */
class TensorUartBridge(inputElements: Int, outputElements: Int, parallelism: Int, clockFrequencyHz: Int, baudRate: Int,
                       inputTable: Option[Seq[Int]] = None) extends Module {
  require(inputElements > 0 && inputElements < Int.MaxValue)
  require(outputElements > 0 && outputElements < Int.MaxValue)
  require(parallelism > 0 && parallelism < Int.MaxValue)

  val io = IO(new Bundle {
    val rx = Input(Bool())
    val tx = Output(Bool())
    val modelIn = new TensorStreamPort(parallelism, 8)
    val modelOut = Flipped(new TensorStreamPort(parallelism, 8))
    val inferenceCycles = Flipped(Valid(UInt(64.W)))
    val fault = Output(Bool())
  })

  private val receiver = Module(new UartRx(clockFrequencyHz, baudRate))
  private val transmitter = Module(new UartTx(clockFrequencyHz, baudRate))
  private val packer = Module(new BytesToTensor(inputElements, parallelism))
  private val serializer = Module(new TensorToBytes(parallelism))
  private val receive :: compute :: transmit :: metadata :: Nil = Enum(4)
  private val state = RegInit(receive)
  private val fault = RegInit(false.B)
  private val received = RegInit(0.U(math.max(1, log2Ceil(inputElements + 1)).W))
  private val produced = RegInit(0.U(math.max(1, log2Ceil(outputElements + 1)).W))
  private val sent = RegInit(0.U(math.max(1, log2Ceil(outputElements + 1)).W))
  private val outputDone = RegInit(false.B)
  private val waitingForStop = RegInit(false.B)
  private val cycleBytes = RegInit(0.U(64.W))
  private val cycleByte = RegInit(0.U(3.W))
  private val acceptingInput = state === receive && received < inputElements.U && !fault
  private val acceptingOutput = (state === compute || state === transmit) && !outputDone && !fault

  receiver.io.rx := io.rx
  io.tx := transmitter.io.tx
  io.fault := fault
  // Quantize each accepted byte once, before tensor packing/storage/commit.
  inputTable match {
    case Some(table) =>
      val quantizer = Module(new InputQuantizer(table))
      quantizer.io.in.bits := receiver.io.out.bits
      quantizer.io.in.valid := receiver.io.out.valid && acceptingInput
      receiver.io.out.ready := quantizer.io.in.ready && acceptingInput
      packer.io.in <> quantizer.io.out
    case None =>
      packer.io.in.bits := receiver.io.out.bits
      packer.io.in.valid := receiver.io.out.valid && acceptingInput
      receiver.io.out.ready := packer.io.in.ready && acceptingInput
  }
  io.modelIn.bits := packer.io.out.bits
  io.modelIn.valid := packer.io.out.valid && state === receive && !fault
  packer.io.out.ready := io.modelIn.ready && state === receive && !fault

  serializer.io.in.bits := io.modelOut.bits
  serializer.io.in.valid := io.modelOut.valid && acceptingOutput
  io.modelOut.ready := serializer.io.in.ready && acceptingOutput
  private val sendingTensor = (state === compute || state === transmit) && !waitingForStop && !fault
  transmitter.io.in.bits := Mux(state === metadata, cycleBytes(7, 0), serializer.io.out.bits.data)
  transmitter.io.in.valid := (Mux(state === metadata, true.B, serializer.io.out.valid && sendingTensor)) &&
    !waitingForStop && !fault
  serializer.io.out.ready := transmitter.io.in.ready && sendingTensor

  // UART cannot backpressure the host wire. Unexpected bytes or errors require reset.
  when(receiver.io.framingError || receiver.io.overrun || (receiver.io.out.valid && !acceptingInput)) { fault := true.B }
  when(packer.io.in.fire) { received := received + 1.U }
  when(io.modelIn.fire && io.modelIn.bits.last) {
    assert(received === inputElements.U)
    state := compute
  }
  when(io.modelOut.fire) {
    val mask = io.modelOut.bits.laneValid
    val contiguous = (1 until parallelism).map(i => !mask(i) || mask(i - 1)).foldLeft(true.B)(_ && _)
    val nextProduced = produced +& PopCount(mask)
    val expectedLast = nextProduced === outputElements.U
    val validMask = mask.asUInt.orR && contiguous && (io.modelOut.bits.last || mask.asUInt.andR)
    when(!validMask || nextProduced > outputElements.U || io.modelOut.bits.last =/= expectedLast) { fault := true.B }
    produced := nextProduced
    when(io.modelOut.bits.last) { outputDone := true.B }
    state := transmit
  }
  when(transmitter.io.in.fire && state =/= metadata) {
    val expectedLast = sent === (outputElements - 1).U
    when(serializer.io.out.bits.last =/= expectedLast) { fault := true.B }
    sent := sent + 1.U
    when(expectedLast) {
      // The entire tensor was computed before draining. Keep its measurement
      // locally while the model releases its final output packet.
      when(!io.inferenceCycles.valid) { fault := true.B }
      cycleBytes := io.inferenceCycles.bits
      cycleByte := 0.U
      state := metadata
    }
  }
  when(transmitter.io.in.fire && state === metadata) {
    cycleBytes := cycleBytes >> 8
    cycleByte := cycleByte + 1.U
    when(cycleByte === 7.U) { waitingForStop := true.B }
  }
  when(state === metadata && waitingForStop && transmitter.io.done && !fault) {
    state := receive
    received := 0.U
    produced := 0.U
    sent := 0.U
    outputDone := false.B
    waitingForStop := false.B
  }
}
