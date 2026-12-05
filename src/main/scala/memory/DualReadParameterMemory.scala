package memory

import chisel3._
import chisel3.util.{HasBlackBoxResource, RegEnable, log2Ceil}

private class DualReadParameterMemoryBank(dataWidth: Int, depth: Int, initFile: String)
    extends BlackBox(Map(
      "DATA_WIDTH" -> dataWidth,
      "DEPTH" -> depth,
      "ADDR_WIDTH" -> math.max(1, log2Ceil(depth)),
      "INIT_FILE" -> initFile
    )) with HasBlackBoxResource {
  private val addressWidth = math.max(1, log2Ceil(depth))
  val io = IO(new Bundle {
    val clock = Input(Clock())
    val enableA = Input(Bool())
    val addressA = Input(UInt(addressWidth.W))
    val dataA = Output(UInt(dataWidth.W))
    val enableB = Input(Bool())
    val addressB = Input(UInt(addressWidth.W))
    val dataB = Output(UInt(dataWidth.W))
  })

  addResource("/DualReadParameterMemory.v")
}

/** Two independently enabled synchronous reads from the same initialized ROM. */
class DualReadParameterMemory(dataWidth: Int, depth: Int, initFile: String) extends RawModule {
  require(dataWidth > 0 && depth > 0)
  private val addressWidth = math.max(1, log2Ceil(depth))
  val io = IO(new Bundle {
    val clock = Input(Clock())
    val enable = Input(Vec(2, Bool()))
    val address = Input(Vec(2, UInt(addressWidth.W)))
    val data = Output(Vec(2, UInt(dataWidth.W)))
  })

  private val initializations = ParameterMemory.banks(depth, initFile)
  private val bankAddressBits = ParameterMemory.bankAddressBits
  private val rowHigh = math.min(addressWidth, bankAddressBits) - 1
  private val select = io.address.map(a =>
    if (initializations.size == 1) 0.U else a(addressWidth - 1, bankAddressBits))
  private val banks = initializations.zipWithIndex.map { case ((size, file), index) =>
    val bank = Module(new DualReadParameterMemoryBank(dataWidth, size, file))
    bank.io.clock := io.clock
    bank.io.enableA := io.enable(0) && select(0) === index.U
    bank.io.addressA := io.address(0)(rowHigh, 0)
    bank.io.enableB := io.enable(1) && select(1) === index.U
    bank.io.addressB := io.address(1)(rowHigh, 0)
    bank
  }
  private val dataByPort = Seq(banks.map(_.io.dataA), banks.map(_.io.dataB))
  for ((data, port) <- dataByPort.zipWithIndex) {
    if (banks.size == 1) io.data(port) := data.head
    else {
      val selected = withClock(io.clock) { RegEnable(select(port), io.enable(port)) }
      io.data(port) := VecInit(data)(selected)
    }
  }
}
