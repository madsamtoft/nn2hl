import chisel3._
import chisel3.util._
import bundles.MemoryBlockIOBundle

class TopMemory(val memSize: Int = 8) extends Module {
  require(memSize > 0)
  private val addrW = math.max(1, log2Ceil(memSize))
  val io = IO(new Bundle {
    val memBlock0IO = new MemoryBlockIOBundle(32, addrW)
    val memBlock1IO = new MemoryBlockIOBundle(32, addrW)
  })
  for (port <- Seq(io.memBlock0IO, io.memBlock1IO)) {
    val bank = Module(new memory.MEMBlock(dataW = 32, N = memSize))
    bank.io <> port
  }
}
