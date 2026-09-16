package helpers

import chisel3._
import chisel3.util._
import chisel3.util.HasBlackBoxResource

// Verilog BlackBox expects UInt ports (bits); we pack/unpack in the wrapper.
class RamTdpWf(dWidth: Int, addrWidth: Int) extends BlackBox(Map(
  "DATA_WIDTH" -> dWidth,
  "ADDR_WIDTH" -> addrWidth
)) with HasBlackBoxResource {
  val io = IO(new Bundle {
    val clk = Input(Clock())

    val a_wr   = Input(Bool())
    val a_addr = Input(UInt(addrWidth.W))
    val a_din  = Input(UInt(dWidth.W))
    val a_dout = Output(UInt(dWidth.W))

    val b_wr   = Input(Bool())
    val b_addr = Input(UInt(addrWidth.W))
    val b_din  = Input(UInt(dWidth.W))
    val b_dout = Output(UInt(dWidth.W))
  })
  addResource("/RamTdpWf.v")
}
