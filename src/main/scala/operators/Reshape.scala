package operators

import chisel3._
import topHelper.DataTypes._

/** Reshapes a tensor without changing its element order or numerical representation.
 *
 * Input and output shapes must contain the same number of elements.
 * Elements are preserved in row-major order.
 *
 * Reshape does not modify the numerical representation, quantization scale,
 * or zero point.
 *
 * This implementation uses only combinational wiring, with no registers or
 * added clock cycles.
 */
class Reshape(inputShape: Seq[Int], outputShape: Seq[Int]) extends Module {

  require(inputShape.nonEmpty && outputShape.nonEmpty)
  require(inputShape.forall(_ > 0), "Input dimensions must be positive")
  require(outputShape.forall(_ > 0), "Output dimensions must be positive")

  private val inputElements = inputShape.product
  private val outputElements = outputShape.product

  require(
    inputElements == outputElements,
    s"Reshape requires the same number of elements: $inputElements != $outputElements"
  )

  val io = IO(new Bundle {
    val in = Input(Vec(inputElements, SInt(activationBitWidth.W)))
    val out = Output(Vec(outputElements, SInt(activationBitWidth.W)))
  })

  for (i <- 0 until inputElements) {
    io.out(i) := io.in(i)
  }
}