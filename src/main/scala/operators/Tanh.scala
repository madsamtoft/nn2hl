package operators

import chisel3._
import topHelper.DataTypes._
import operatorHelper.TanhLUT
import topHelper.TensorUtils._

/** Applies a quantized hyperbolic tangent activation element-wise using a lookup table.
 *
 * Input/output tensors use:
 *   input:  [element]
 *   output: [element]
 *
 * Input and output values use the globally defined activation bit width.
 * The lookup table is generated at elaboration time from the input and output
 * quantization parameters. Each possible signed input value maps to a quantized
 * approximation of tanh using:
 *
 *   realInput  = (input - inputZeroPoint) * inputScale
 *   realOutput = tanh(realInput)
 *   output     = round(realOutput / outputScale) + outputZeroPoint
 *
 * The resulting output is clamped to the range representable by the activation
 * bit width. The implementation is fully combinational, with one lookup
 * performed for each input element.
 */
class Tanh(
            shape: Seq[Int],
            inputScale: Double,
            outputScale: Double,
            inputZeroPoint: Int = 0,
            outputZeroPoint: Int = 0
          ) extends Module {

  require(shape.nonEmpty, "Tanh shape must not be empty")
  require(shape.forall(_ > 0), "Tanh dimensions must be positive")

  val io = IO(new Bundle {
    val in = Input(tensor(shape, SInt(activationBitWidth.W)))
    val out = Output(tensor(shape, SInt(activationBitWidth.W)))
  })

  val table = TanhLUT.generate(
    activationBitWidth,
    activationBitWidth,
    inputScale,
    outputScale,
    inputZeroPoint,
    outputZeroPoint
  )

  val lut = VecInit(table.map(_.S(activationBitWidth.W)))

  val numElements = shape.product

  val flatIn = io.in.asTypeOf(
    Vec(numElements, SInt(activationBitWidth.W))
  )

  val flatOut = Wire(
    Vec(numElements, SInt(activationBitWidth.W))
  )

  for (i <- 0 until numElements) {
    val index = flatIn(i).asUInt ^ (1 << (activationBitWidth - 1)).U
    flatOut(i) := lut(index)
  }

  io.out := flatOut.asTypeOf(chiselTypeOf(io.out))
}