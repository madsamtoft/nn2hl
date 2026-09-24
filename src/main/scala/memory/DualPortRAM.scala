package memory

import chisel3._
import chisel3.util._
import helpers.BuildMode

/** Memory-branch RAM wrapper. The optional backend argument avoids changing global state in tests. */
class DualPortRAM[T <: Data](gen: T, n: Int, useFpgaRam: Boolean = BuildMode.useFpgaRam) extends Module {
  require(n > 0)
  private val addrW = math.max(1, log2Ceil(n))
  private val dataW = gen.getWidth
  require(dataW > 0)

  val io = IO(new Bundle {
    val data_a = Input(gen)
    val addr_a = Input(UInt(addrW.W))
    val wren_a = Input(Bool())
    val q_a = Output(gen)
    val data_b = Input(gen)
    val addr_b = Input(UInt(addrW.W))
    val wren_b = Input(Bool())
    val q_b = Output(gen)
  })

  if (useFpgaRam) {
    val ram = Module(new RamTdpWf(dataW, addrW))
    ram.io.clk := clock
    ram.io.a_wr := io.wren_a
    ram.io.a_addr := io.addr_a
    ram.io.a_din := io.data_a.asUInt
    io.q_a := ram.io.a_dout.asTypeOf(gen)
    ram.io.b_wr := io.wren_b
    ram.io.b_addr := io.addr_b
    ram.io.b_din := io.data_b.asUInt
    io.q_b := ram.io.b_dout.asTypeOf(gen)
  } else {
    val mem = SyncReadMem(n, gen)
    when(io.wren_a) { mem.write(io.addr_a, io.data_a) }
    io.q_a := mem.read(io.addr_a, !io.wren_a)
    when(io.wren_b) { mem.write(io.addr_b, io.data_b) }
    io.q_b := mem.read(io.addr_b, !io.wren_b)
  }
}
