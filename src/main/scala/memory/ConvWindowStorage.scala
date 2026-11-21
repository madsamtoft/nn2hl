package memory

import chisel3._
import chisel3.util._
import control.Window

/** Kernel-height row slots, partitioned by column for packed refill writes.
  * All input channels share each slot. Reads are synchronous; the window snapshot
  * is retained separately so channel-group replay never rereads activation RAM.
  */
class ConvWindowStorage(p: Window, lanes: Int, width: Int) extends Module {
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  private val words = (p.width + lanes - 1) / lanes
  private val depth = p.inChannels * words
  val io = IO(new Bundle {
    val write = Input(Bool())
    val writeSlot = Input(UInt(bits(p.kernelSize).W))
    val writeWord = Input(UInt(bits(depth).W))
    val writeMask = Input(Vec(lanes, Bool()))
    val writeData = Input(Vec(lanes, SInt(width.W)))
    val read = Input(Bool())
    val readSlot = Input(UInt(bits(p.kernelSize).W))
    val readWord = Input(UInt(bits(depth).W))
    val readBank = Input(UInt(bits(lanes).W))
    val readData = Output(SInt(width.W))
    val snapshotWrite = Input(Bool())
    val snapshotEntry = Input(Bool())
    val replayEntry = Input(Bool())
    val snapshotIndex = Input(UInt(bits(p.taps).W))
    val snapshotData = Input(SInt(width.W))
    val tap = Input(UInt(bits(p.taps).W))
    val operand = Output(SInt(width.W))
  })
  val returned = for (slot <- 0 until p.kernelSize; bank <- 0 until lanes) yield {
    if (depth == 1) {
      // Contents and response data are uninitialized, as with SyncReadMem.
      // BufferedConvControl excludes refill/read collisions; their data is
      // outside the supported contract. Never bypass the synchronous read.
      val word = Reg(SInt(width.W))
      val select = io.read && io.readSlot === slot.U && io.readBank === bank.U
      when(io.write && io.writeSlot === slot.U && io.writeMask(bank)) {
        word := io.writeData(bank)
      }
      val data = RegEnable(word, select)
      RegNext(select, false.B) -> data
    } else {
      val ram = SyncReadMem(depth, SInt(width.W))
      val select = io.read && io.readSlot === slot.U && io.readBank === bank.U
      val data = ram.read(io.readWord, select)
      when(io.write && io.writeSlot === slot.U && io.writeMask(bank)) {
        ram.write(io.writeWord, io.writeData(bank))
      }
      RegNext(select, false.B) -> data
    }
  }
  io.readData := Mux1H(returned)
  val snapshots = Seq.fill(2)(Reg(Vec(p.taps, SInt(width.W))))
  for (entry <- 0 until 2) {
    when(io.snapshotWrite && io.snapshotEntry === (entry == 1).B) {
      snapshots(entry)(io.snapshotIndex) := io.snapshotData
    }
  }
  io.operand := Mux(io.replayEntry, snapshots(1)(io.tap), snapshots(0)(io.tap))
}
