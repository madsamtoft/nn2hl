package operators

import chisel3._
import topHelper.DataTypes._

/** Flattens a [channels][height][width] tensor into a one-dimensional vector.
 *
 * Preserves signed values in channel, row, column order, with columns varying fastest.
 *
 * The input and output use the globally defined activation bit width. Flattening
 * does not modify the numerical representation, quantization scale, or zero point.
 *
 * This implementation uses only combinational wiring, with no registers or added
 * clock cycles.
 */
class Flatten(channels: Int, height: Int, width: Int) extends Module {

  require(channels > 0 && height > 0 && width > 0)

  private val numElements = channels * height * width

  val io = IO(new Bundle {
    val in = Input(Vec(channels, Vec(height, Vec(width, SInt(activationBitWidth.W)))))
    val out = Output(Vec(numElements, SInt(activationBitWidth.W)))
  })

  for { c <- 0 until channels; h <- 0 until height; w <- 0 until width } {
    val index = c * height * width + h * width + w
    io.out(index) := io.in(c)(h)(w)
  }
}