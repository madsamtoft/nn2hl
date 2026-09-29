package fpga

import chisel3._
import chisel3.util._
import stream.TensorBeat

class TensorUartByte extends Bundle {
  val data = UInt(8.W)
  val last = Bool()
}

/** Packs row-major bytes into beats, including a partial final beat. */
class BytesToTensor(inputElements: Int, parallelism: Int) extends Module {
  require(inputElements > 0 && parallelism > 0)
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(UInt(8.W)))
    val out = Decoupled(new TensorBeat(parallelism, 8))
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
    val in = Flipped(Decoupled(new TensorBeat(parallelism, 8)))
    val out = Decoupled(new TensorUartByte)
  })

  private val saved = Reg(new TensorBeat(parallelism, 8))
  private val valid = RegInit(false.B)
  private val lane = RegInit(0.U(math.max(1, log2Ceil(parallelism)).W))
  private val remaining = RegInit(0.U(math.max(1, log2Ceil(parallelism + 1)).W))

  io.in.ready := !valid
  io.out.valid := valid
  io.out.bits.data := saved.data(lane).asUInt
  io.out.bits.last := saved.last && remaining === 1.U

  when(io.in.fire) {
    saved := io.in.bits
    remaining := PopCount(io.in.bits.laneValid)
    lane := 0.U
    valid := true.B
  }
  when(io.out.fire) {
    remaining := remaining - 1.U
    when(remaining === 1.U) { valid := false.B }.otherwise { lane := lane + 1.U }
  }
}

/** Fixed-length request/response transport. One complete tensor per transaction.
  * Receive all input bytes, run the model while buffering all output bytes,
  * then transmit the complete response. The host must wait before sending again.
  */
class TensorUartBridge(inputElements: Int, outputElements: Int, parallelism: Int, clockFrequencyHz: Int, baudRate: Int) extends Module {
  require(inputElements > 0 && inputElements < Int.MaxValue)
  require(outputElements > 0 && outputElements < Int.MaxValue)
  require(parallelism > 0 && parallelism < Int.MaxValue)

  val io = IO(new Bundle {
    val rx = Input(Bool())
    val tx = Output(Bool())
    val modelIn = Decoupled(new TensorBeat(parallelism, 8))
    val modelOut = Flipped(Decoupled(new TensorBeat(parallelism, 8)))
    val fault = Output(Bool())
  })

  private val receiver = Module(new UartRx(clockFrequencyHz, baudRate))
  private val transmitter = Module(new UartTx(clockFrequencyHz, baudRate))
  private val inputBuffer = Module(new Queue(UInt(8.W), inputElements))
  private val outputBuffer = Module(new Queue(UInt(8.W), outputElements))
  private val packer = Module(new BytesToTensor(inputElements, parallelism))
  private val serializer = Module(new TensorToBytes(parallelism))

  private val receive :: compute :: transmit :: Nil = Enum(3)
  private val state = RegInit(receive)
  private val fault = RegInit(false.B)
  private val received = RegInit(0.U(math.max(1, log2Ceil(inputElements + 1)).W))
  private val produced = RegInit(0.U(math.max(1, log2Ceil(outputElements + 1)).W))
  private val buffered = RegInit(0.U(math.max(1, log2Ceil(outputElements + 1)).W))
  private val sent = RegInit(0.U(math.max(1, log2Ceil(outputElements + 1)).W))
  private val inputDone = RegInit(false.B)
  private val outputDone = RegInit(false.B)
  private val waitingForStop = RegInit(false.B)

  receiver.io.rx := io.rx
  io.tx := transmitter.io.tx
  io.fault := fault

  inputBuffer.io.enq.bits := receiver.io.out.bits
  inputBuffer.io.enq.valid := receiver.io.out.valid && state === receive && !fault
  receiver.io.out.ready := inputBuffer.io.enq.ready && state === receive && !fault
  packer.io.in.bits := inputBuffer.io.deq.bits
  packer.io.in.valid := inputBuffer.io.deq.valid && state === compute && !fault
  inputBuffer.io.deq.ready := packer.io.in.ready && state === compute && !fault
  io.modelIn.bits := packer.io.out.bits
  io.modelIn.valid := packer.io.out.valid && state === compute && !fault
  packer.io.out.ready := io.modelIn.ready && state === compute && !fault

  serializer.io.in.bits := io.modelOut.bits
  serializer.io.in.valid := io.modelOut.valid && state === compute && !outputDone && !fault
  io.modelOut.ready := serializer.io.in.ready && state === compute && !outputDone && !fault
  outputBuffer.io.enq.bits := serializer.io.out.bits.data
  outputBuffer.io.enq.valid := serializer.io.out.valid && state === compute && !outputDone && !fault
  serializer.io.out.ready := outputBuffer.io.enq.ready && state === compute && !outputDone && !fault

  transmitter.io.in.bits := outputBuffer.io.deq.bits
  transmitter.io.in.valid := outputBuffer.io.deq.valid && state === transmit && !waitingForStop && !fault
  outputBuffer.io.deq.ready := transmitter.io.in.ready && state === transmit && !waitingForStop && !fault

  // A corrupted transaction is halted until RESET; it cannot silently shift frames.
  when(receiver.io.framingError || receiver.io.overrun || (receiver.io.out.valid && state =/= receive)) { fault := true.B }

  when(inputBuffer.io.enq.fire) {
    received := received + 1.U
    when(received === (inputElements - 1).U) { state := compute }
  }
  when(io.modelIn.fire && io.modelIn.bits.last) { inputDone := true.B }

  when(io.modelOut.fire) {
    val mask = io.modelOut.bits.laneValid
    val contiguous = (1 until parallelism).map(i => !mask(i) || mask(i - 1)).foldLeft(true.B)(_ && _)
    val nextProduced = produced +& PopCount(mask)
    val expectedLast = nextProduced === outputElements.U
    val validMask = mask.asUInt.orR && contiguous && (io.modelOut.bits.last || mask.asUInt.andR)
    when(!validMask || nextProduced > outputElements.U || io.modelOut.bits.last =/= expectedLast) { fault := true.B }
    produced := nextProduced
  }
  when(outputBuffer.io.enq.fire) {
    val expectedLast = buffered === (outputElements - 1).U
    when(serializer.io.out.bits.last =/= expectedLast) { fault := true.B }
    buffered := buffered + 1.U
    when(expectedLast) { outputDone := true.B }
  }

  when(state === compute && inputDone && outputDone && !fault) { state := transmit }
  when(transmitter.io.in.fire) {
    sent := sent + 1.U
    when(sent === (outputElements - 1).U) { waitingForStop := true.B }
  }
  when(state === transmit && waitingForStop && transmitter.io.done && !fault) {
    state := receive
    received := 0.U
    produced := 0.U
    buffered := 0.U
    sent := 0.U
    inputDone := false.B
    outputDone := false.B
    waitingForStop := false.B
  }
}
