package memory

import chisel3._
import chisel3.util._
import helpers.{BuildMode}
import memory.helper.StreamTypes.TensorBeat
import operators.helper.TensorStream.{counterWidth, finalBeat, laneAddress}

/** Two tensor banks, each striped by input lane, with one read port per stripe.
  * Fill and compute use independent bank pointers. A full bank belongs to the
  * consumer until release; unread/partially filled banks are never overwritten.
  *
  * Hold readAddress/readMask stable while readEnable is high. Keep readEnable
  * high until readIssuedAll, then lower it for at least one cycle. readData is
  * complete one cycle after readIssuedAll and remains stable until another read.
  * Conflicting addresses in a stripe are serialized; identical reads broadcast.
  */
class PingPongTensorBuffer(elements: Int, lanes: Int, dataWidth: Int, readPorts: Int,
                          useFpgaRam: Boolean = BuildMode.useFpgaRam) extends Module {
  require(elements > 0 && lanes > 0 && dataWidth > 0 && readPorts > 0)
  private val stripes = math.min(lanes, elements)
  private val rows = (elements + lanes - 1) / lanes
  private val addressWidth = counterWidth(elements)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(lanes, dataWidth)))
    val available = Output(Bool())
    val release = Input(Bool())
    val readEnable = Input(Bool())
    val readAddress = Input(Vec(readPorts, UInt(addressWidth.W)))
    val readMask = Input(Vec(readPorts, Bool()))
    val readIssuedAll = Output(Bool())
    val readData = Output(Vec(readPorts, SInt(dataWidth.W)))
  })

  val writeBank = RegInit(false.B)
  val readBank = RegInit(false.B)
  val full = RegInit(VecInit(Seq.fill(2)(false.B)))
  val writeIndex = RegInit(0.U(addressWidth.W))
  val lastWrite = finalBeat(writeIndex, lanes, elements)
  io.in.ready := !reset.asBool && !full(writeBank.asUInt)
  io.available := !reset.asBool && full(readBank.asUInt)

  when(io.in.fire) {
    assert(io.in.bits.last === lastWrite, "Tensor boundary does not match input size")
    for (lane <- 0 until lanes) {
      assert(io.in.bits.laneValid(lane) === laneAddress(writeIndex, lane, elements).valid,
        "Unexpected input lane mask")
    }
    when(lastWrite) {
      writeIndex := 0.U
      writeBank := !writeBank
    }.otherwise {
      writeIndex := writeIndex + lanes.U
    }
  }
  when(io.release) { readBank := !readBank }
  for (bank <- 0 until 2) {
    when(io.release && readBank === (bank == 1).B) { full(bank) := false.B }
    when(io.in.fire && lastWrite && writeBank === (bank == 1).B) { full(bank) := true.B }
  }

  val served = RegInit(VecInit(Seq.fill(readPorts)(false.B)))
  val savedData = Reg(Vec(readPorts, SInt(dataWidth.W)))
  val grants = Wire(Vec(stripes, Vec(readPorts, Bool())))
  val returned = Wire(Vec(stripes, Vec(readPorts, Bool())))
  val stripeData = Wire(Vec(stripes, SInt(dataWidth.W)))

  for (stripe <- 0 until stripes) {
    val candidates = VecInit((0 until readPorts).map { port =>
      io.readEnable && io.available && !reset.asBool && io.readMask(port) && !served(port) &&
        io.readAddress(port) % lanes.U === stripe.U
    })
    val any = candidates.asUInt.orR
    val selected = PriorityMux((0 until readPorts).map(p => candidates(p) -> io.readAddress(p)))
    val row = Mux(any, selected / lanes.U, 0.U)
    for (port <- 0 until readPorts) {
      grants(stripe)(port) := candidates(port) && io.readAddress(port) === selected
      returned(stripe)(port) := RegNext(grants(stripe)(port), false.B)
    }
    val outputs = (0 until 2).map { bank =>
      val ram = Module(new DualPortRAM(UInt(dataWidth.W), rows, useFpgaRam))
      ram.suggestName(s"bank_${bank}_stripe_$stripe")
      ram.io.data_a := io.in.bits.data(stripe).asUInt
      ram.io.addr_a := writeIndex / lanes.U
      ram.io.wren_a := io.in.fire && writeBank === (bank == 1).B && io.in.bits.laneValid(stripe)
      ram.io.data_b := 0.U
      ram.io.addr_b := row
      ram.io.wren_b := false.B
      ram.io.q_b.asSInt
    }
    val responseBank = RegEnable(readBank, any)
    stripeData(stripe) := Mux(responseBank, outputs(1), outputs(0))
  }

  val issued = Wire(Vec(readPorts, Bool()))
  for (port <- 0 until readPorts) {
    issued(port) := (0 until stripes).map(s => grants(s)(port)).reduce(_ || _)
    val hasResponse = (0 until stripes).map(s => returned(s)(port)).reduce(_ || _)
    val response = Mux1H((0 until stripes).map(s => returned(s)(port) -> stripeData(s)))
    when(hasResponse) { savedData(port) := response }
    io.readData(port) := Mux(io.readMask(port), Mux(hasResponse, response, savedData(port)), 0.S)
    when(!io.readEnable) { served(port) := false.B }
      .elsewhen(issued(port)) { served(port) := true.B }
  }
  io.readIssuedAll := io.readEnable && io.available &&
    (0 until readPorts).map(p => !io.readMask(p) || served(p) || issued(p)).reduce(_ && _)

  when(!reset.asBool) {
    when(io.release) {
      assert(io.available, "Cannot release an incomplete tensor")
      assert(!io.readEnable, "Cannot release during an input read")
    }
    when(io.readEnable) {
      assert(io.available, "Cannot read an incomplete tensor")
      for (port <- 0 until readPorts) {
        when(io.readMask(port)) { assert(io.readAddress(port) < elements.U) }
      }
    }
    when(io.in.fire && io.available) {
      assert(writeBank =/= readBank, "Cannot overwrite the compute bank")
    }
  }
}
