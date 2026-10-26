package memory

import chisel3._
import chisel3.util._
import control.Window

/** Kernel-height rows plus one spare, partitioned by column for refill writes.
  * All input channels share each slot. The spare can be filled while the current
  * window's rows are read. Scalar reads are synchronous and may issue every clock.
  */
class ConvWindowStorage(p: Window, lanes: Int, width: Int) extends Module {
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  private val words = (p.width + lanes - 1) / lanes
  private val depth = p.inChannels * words
  private val slots = p.kernelSize + 1
  val io = IO(new Bundle {
    val write = Input(Bool())
    val writeSlot = Input(UInt(bits(slots).W))
    val writeWord = Input(UInt(bits(depth).W))
    val writeMask = Input(Vec(lanes, Bool()))
    val writeData = Input(Vec(lanes, SInt(width.W)))
    val read = Input(Bool())
    val readSlot = Input(UInt(bits(slots).W))
    val readWord = Input(UInt(bits(depth).W))
    val readBank = Input(UInt(bits(lanes).W))
    val readData = Output(SInt(width.W))
  })
  val returned = for (slot <- 0 until slots; bank <- 0 until lanes) yield {
    val ram = SyncReadMem(depth, SInt(width.W))
    val select = io.read && io.readSlot === slot.U && io.readBank === bank.U
    val data = ram.read(io.readWord, select)
    when(io.write && io.writeSlot === slot.U && io.writeMask(bank)) {
      ram.write(io.writeWord, io.writeData(bank))
    }
    RegNext(select, false.B) -> data
  }
  io.readData := Mux1H(returned)
  when(io.read && io.write) {
    assert(io.readSlot =/= io.writeSlot, "Prefetch must not overwrite a row being read")
  }
}
