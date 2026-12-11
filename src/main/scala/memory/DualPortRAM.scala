package memory

import chisel3._
import chisel3.util._

/** Two independently enabled synchronous ports on one storage array.
  * Callers must exclude cross-port write collisions and read/write collisions.
  */
class DualPortRAM[T <: Data](gen: T, n: Int, useFpgaRam: Boolean = false) extends Module {
  require(n > 0 && gen.getWidth > 0)
  private val addrW = math.max(1, log2Ceil(n))
  val io = IO(new Bundle {
    val en_a = Input(Bool())
    val data_a = Input(gen)
    val addr_a = Input(UInt(addrW.W))
    val wren_a = Input(Bool())
    val q_a = Output(gen)
    val en_b = Input(Bool())
    val data_b = Input(gen)
    val addr_b = Input(UInt(addrW.W))
    val wren_b = Input(Bool())
    val q_b = Output(gen)
  })
  if (useFpgaRam && n == 1) {
    // Vivado cannot infer a one-word true dual-port RAM.
    val word = Reg(gen)
    val writeA = io.en_a && io.wren_a
    val writeB = io.en_b && io.wren_b
    when(writeA || writeB) {
      word := Mux(writeA, io.data_a, io.data_b)
    }
    io.q_a := RegEnable(Mux(io.wren_a, io.data_a, word), io.en_a)
    io.q_b := RegEnable(Mux(io.wren_b, io.data_b, word), io.en_b)
  } else if (useFpgaRam) {
    val ram = Module(new RamTdpWf(gen.getWidth, addrW, n))
    ram.io.clk := clock
    ram.io.a_en := io.en_a
    ram.io.a_wr := io.wren_a
    ram.io.a_addr := io.addr_a
    ram.io.a_din := io.data_a.asUInt
    io.q_a := ram.io.a_dout.asTypeOf(gen)
    ram.io.b_en := io.en_b
    ram.io.b_wr := io.wren_b
    ram.io.b_addr := io.addr_b
    ram.io.b_din := io.data_b.asUInt
    io.q_b := ram.io.b_dout.asTypeOf(gen)
  } else {
    val mem = SyncReadMem(n, gen)
    when(io.en_a && io.wren_a) { mem.write(io.addr_a, io.data_a) }
    io.q_a := mem.read(io.addr_a, io.en_a && !io.wren_a)
    when(io.en_b && io.wren_b) { mem.write(io.addr_b, io.data_b) }
    io.q_b := mem.read(io.addr_b, io.en_b && !io.wren_b)
  }
}
