package operators

import chisel3._
import chisel3.util._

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
 * This implementation is fully combinational and does not attempt to
 * optimize multiplier usage, hardware area, or throughput.
 */
class Linear(inFeatures: Int, outFeatures: Int, bitWidth: Int, biasWidth: Int = 32) extends Module {

  require(inFeatures > 0)
  require(outFeatures > 0)
  require(bitWidth > 0)
  require(biasWidth > 0)

  private val resultWidth = math.max(2 * bitWidth + log2Ceil(inFeatures), biasWidth) + 1

  val io = IO(new Bundle {
    val in = Input(Vec(inFeatures, SInt(bitWidth.W)))
    val weights = Input(Vec(outFeatures, Vec(inFeatures, SInt(bitWidth.W))))
    val bias = Input(Vec(outFeatures, SInt(biasWidth.W)))
    val out = Output(Vec(outFeatures, SInt(resultWidth.W)))
  })

  for (o <- 0 until outFeatures) {
    val products = for (i <- 0 until inFeatures) yield {
      (io.in(i) * io.weights(o)(i)).pad(resultWidth)
    }
    val sum = products.reduce(_ + _)

    io.out(o) := sum + io.bias(o).pad(resultWidth)}
}