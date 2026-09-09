package operators

import chisel3._
import topHelper.DataTypes._

/** Computes a signed fully connected (linear) layer.
 *
 * Input:
 *   in:      [input feature]
 *   weights: [output feature][input feature]
 *   bias:    [output feature]
 *
 * Output:
 *   out:     [output feature]
 *
 * Each output is computed as:
 *
 *   out[o] = bias[o] + sum(in[i] * weights[o][i])
 *
 * Inputs and weights use the globally defined activation and weight bit widths.
 * Products are accumulated with the globally defined accumulator bit width,
 * and biases use the globally defined bias bit width.
 *
 * The output remains in the accumulator domain. Activation and requantization
 * are handled separately.
 *
 * This implementation is fully combinational and does not attempt to
 * optimize multiplier usage, hardware area, or throughput.
 */
class Linear(inFeatures: Int, outFeatures: Int) extends Module {

  require(inFeatures > 0)
  require(outFeatures > 0)

  val io = IO(new Bundle {
    val in = Input(Vec(inFeatures, SInt(activationBitWidth.W)))
    val weights = Input(Vec(outFeatures, Vec(inFeatures, SInt(weightBitWidth.W))))
    val bias = Input(Vec(outFeatures, SInt(biasBitWidth.W)))
    val out = Output(Vec(outFeatures, SInt(accumulatorBitWidth.W)))
  })

  for (o <- 0 until outFeatures) {
    val products = for (i <- 0 until inFeatures) yield {
      (io.in(i) * io.weights(o)(i)).pad(accumulatorBitWidth)
    }

    val sum = products.reduce(_ + _)

    io.out(o) := sum + io.bias(o).pad(accumulatorBitWidth)
  }
}