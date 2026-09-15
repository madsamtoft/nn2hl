package operators

import chisel3._
import topHelper.DataTypes._

/** Applies ReLU element-wise to a tensor of arbitrary shape.
 *
 * The tensor is represented as a flattened Vec while `shape`
 * describes its logical dimensions.
 */
class ReLu(shape: Seq[Int]) extends Module {
  require(shape.nonEmpty, "ReLU shape must not be empty")
  require(shape.forall(_ > 0), "ReLU dimensions must be positive")

  private val ioElements = shape.product

  val io = IO(new Bundle {
    val in  = Input(Vec(ioElements, SInt(accumulatorBitWidth.W)))
    val out = Output(Vec(ioElements, SInt(accumulatorBitWidth.W)))
  })

  for (i <- 0 until ioElements) {
    io.out(i) := Mux(
      io.in(i) < 0.S,
      0.S(accumulatorBitWidth.W),
      io.in(i)
    )
  }
}