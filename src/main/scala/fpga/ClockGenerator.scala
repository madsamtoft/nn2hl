package fpga

import chisel3._
import chisel3.util.HasBlackBoxResource

/** Vendor-independent interface; Vivado supplies nn2hl_clock_wizard. */
class ClockGenerator extends BlackBox with HasBlackBoxResource {
  override def desiredName: String = "FpgaClockGenerator"
  val io = IO(new Bundle {
    val clk_in = Input(Clock())
    val reset = Input(Bool())
    val clk_out = Output(Clock())
    val locked = Output(Bool())
  })
  addResource("/FpgaClockGenerator.v")
}
