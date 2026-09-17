package memory

import chisel3._
import chisel3.util._
import bundles.MemoryBlockIOBundle

/** Streams addresses 0 through inputCount-1 once, then stops issuing reads.
  * A separate counter writes each valid result sequentially to the opposite bank. sourceBank is held by Top for a whole operation. Read responses take one cycle.
  */
class MemHandler(val memSize: Int) extends Module {
  require(memSize > 0)
  private val addrW = math.max(1, log2Ceil(memSize))
  val io = IO(new Bundle {
    val memBlock0IO = Flipped(new MemoryBlockIOBundle(32, addrW))
    val memBlock1IO = Flipped(new MemoryBlockIOBundle(32, addrW))
    val sourceBank = Input(Bool())
    val start = Input(Bool())
    val inputCount = Input(UInt(32.W))
    val writeEnable = Input(Bool())
    val writeAddress = Output(UInt(32.W))
    val writeData = Input(SInt(32.W))
    val dataOut = Output(SInt(32.W))
    val dataValid = Output(Bool())
  })
  val running = RegInit(false.B)
  val address = RegInit(0.U(32.W))
  val writeCounter = RegInit(0.U(32.W))
  io.writeAddress := writeCounter
  when(io.start && !running) {
    writeCounter := 0.U
  }.elsewhen(io.writeEnable && writeCounter < memSize.U) {
    writeCounter := writeCounter + 1.U
  }
  val count = RegInit(0.U(32.W))
  when(io.start && !running) {
    assert(io.inputCount > 0.U && io.inputCount <= memSize.U)
    count := io.inputCount
    address := 0.U
    running := io.inputCount > 0.U && io.inputCount <= memSize.U
  }
  when(running) {
    when(address === count - 1.U) {
      running := false.B
    }.otherwise { address := address + 1.U }
  }
  for ((port, index) <- Seq(io.memBlock0IO, io.memBlock1IO).zipWithIndex) {
    val source = io.sourceBank === (index == 1).B
    port.readEnable := running && source
    port.readAddress := address
    port.writeEnable := io.writeEnable && !source && writeCounter < memSize.U
    port.writeAddress := writeCounter
    port.writeData := io.writeData
  }
  val responsePending = RegNext(running, false.B)
  when(io.writeEnable) { assert(writeCounter < memSize.U) }
  val responseBank = RegNext(io.sourceBank, false.B)
  io.dataValid := responsePending && Mux(responseBank, io.memBlock1IO.readValid, io.memBlock0IO.readValid)
  io.dataOut := Mux(io.dataValid,
    Mux(responseBank, io.memBlock1IO.readData, io.memBlock0IO.readData), 0.S)
}
