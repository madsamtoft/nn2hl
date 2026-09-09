package operators

import chisel3._
/** Applies ReLU to each signed input: negative values become zero,
  * while zero and positive values pass through unchanged.
  * Vector size and bit width are set when generating hardware.
  * Uses combinational logic with no registers or added clock cycles.
  */

//features: number of inputs
class ReLu(features: Int, bitWidth: Int) extends Module {
  require(features > 0 && bitWidth > 0)

  val io = IO(new Bundle {
    val in = Input(Vec(features, SInt(bitWidth.W)))
    val out = Output(Vec(features, SInt(bitWidth.W)))
  })

  for (i <- 0 until features) {
    io.out(i) := Mux(io.in(i) < 0.S, 0.S(bitWidth.W), io.in(i))
  }
}
