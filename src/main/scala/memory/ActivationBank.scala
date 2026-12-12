package memory

import chisel3._
import chisel3.util._

/** One physical scalar bank. Empty logical partitions contain no storage
  * and must never receive read or write requests.
  */
class ActivationBank(val logicalDepth: Int, width: Int) extends Module {
  require(logicalDepth >= 0 && width > 0)

  val depth: Int = logicalDepth max 1

  val io = IO(new Bundle {
    val readEnable = Input(Bool())
    val readRow = Input(UInt(math.max(1, log2Ceil(depth)).W))
    val readData = Output(SInt(width.W))
    val readValid = Output(Bool())
    val writeEnable = Input(Bool())
    val writeRow = Input(UInt(math.max(1, log2Ceil(depth)).W))
    val writeData = Input(SInt(width.W))
  })

  if (logicalDepth > 0) {
    val ram = SyncReadMem(depth, SInt(width.W))

    io.readData := ram.read(io.readRow, io.readEnable)
    io.readValid := RegNext(io.readEnable, false.B)

    when(io.writeEnable) {
      ram.write(io.writeRow, io.writeData)
    }

    when(io.readEnable) {
      assert(io.readRow < logicalDepth.U, "Read outside populated bank")
    }

    when(io.writeEnable) {
      assert(io.writeRow < logicalDepth.U, "Write outside populated bank")
    }

    assert(!(io.readEnable && io.writeEnable), "A bank cannot change tensor ownership mid-access")
  } else {
    io.readData := 0.S(width.W)
    io.readValid := false.B

    assert(!io.readEnable, "Read from empty bank")
    assert(!io.writeEnable, "Write to empty bank")
  }
}

/** Host geometry and wire-only address translation for power-of-two banking. */
case class ActivationBanking(capacity: Int, parallelism: Int) {
  require(capacity > 0 && capacity < Int.MaxValue)
  require(parallelism > 0 && isPow2(parallelism))
  val bankBits: Int = log2Ceil(parallelism)
  val depths: Vector[Int] = Vector.tabulate(parallelism) { b =>
    if (b >= capacity) 0 else (capacity - 1 - b) / parallelism + 1
  }
  require(depths.map(BigInt(_)).sum == capacity)
  def bank(address: UInt): UInt =
    if (parallelism == 1) 0.U(1.W) else address.pad(bankBits)(bankBits - 1, 0)
  def row(address: UInt): UInt =
    if (parallelism == 1) address else (address >> bankBits).pad(1)

  // In dual-port mode the two lane halves select opposite ports of each bank.
  private[memory] def matchesPort(address: UInt, lane: Int, port: Int, dualPort: Boolean): Bool =
    if (dualPort) bank(address) === (port / 2).U && (lane / parallelism == port % 2).B
    else bank(address) === port.U
}
