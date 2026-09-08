package operators

import chisel3._
import topHelper.DataTypes._

/** Applies ReLU to each signed input: negative values become zero,
 * while zero and positive values pass through unchanged.
 *
 * Input and output values use the globally defined accumulator bit width.
 * ReLU does not change the quantization domain or numerical representation.
 *
 * Uses combinational logic with no registers or added clock cycles.
 */
class ReLu(features: Int) extends Module {
  require(features > 0)

  val io = IO(new Bundle {
    val in = Input(Vec(features, SInt(accumulatorBitWidth.W)))
    val out = Output(Vec(features, SInt(accumulatorBitWidth.W)))
  })

  for (i <- 0 until features) {
    io.out(i) := Mux(io.in(i) < 0.S, 0.S(accumulatorBitWidth.W), io.in(i))
  }
}