package operators

import chisel3._

import topHelper.TensorUtils._
/** Requantizes a signed fixed-point tensor into a lower-bit signed representation.
 *
 * The input is multiplied by a fixed-point approximation of the quantization
 * scale using 32 fractional bits. The result is rounded to nearest with ties
 * to even, shifted by the output zero-point, and saturated to the representable
 * output range.
 *
 * The operation is applied recursively to every element of the input tensor.
 */
class Requantize(shape: Seq[Int], inputWidth: Int, outputWidth: Int, scale: Double,
                 outputZeroPoint: Int, parallelism: Int) extends Module {
  require(shape.nonEmpty, "Requantize shape must not be empty")
  require(shape.forall(_ > 0), "Requantize dimensions must be positive")
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  private val fractionalBits = 30
  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))

  require(multiplier > 0, s"Scale $scale is too small to represent")

  private val multiplierWidth = multiplier.bitLength + 1

  private val minValue = -(BigInt(1) << (outputWidth - 1))
  private val maxValue = (BigInt(1) << (outputWidth - 1)) - 1

  val io = IO(new Bundle {
    val in = Input(tensor(shape, SInt(inputWidth.W)))
    val out = Output(tensor(shape, SInt(outputWidth.W)))
  })

  // Requantization
  private def requantize(in: Data, out: Data): Unit =
    (in, out) match {
      case (inValue: SInt, outValue: SInt) =>
        val product = inValue * multiplier.S(multiplierWidth.W)
        val integerPart = (product >> fractionalBits).asSInt
        val guard = product(fractionalBits - 1)
        val sticky = if (fractionalBits > 1) product(fractionalBits - 2, 0).orR else false.B
        val lsb = integerPart(0)
        val roundUp = guard && (sticky || lsb)
        val rounded = integerPart + Mux(roundUp, 1.S, 0.S)
        val shiftedZeroPoint = rounded + outputZeroPoint.S
        outValue := Mux(shiftedZeroPoint > maxValue.S, maxValue.S(outputWidth.W),
          Mux(shiftedZeroPoint < minValue.S, minValue.S(outputWidth.W), shiftedZeroPoint)
        )
      case (inVec: Vec[_], outVec: Vec[_]) =>
        inVec.getElements.zip(outVec.getElements).foreach { case (inElement, outElement) =>
          requantize(inElement, outElement)
        }
      case _ =>
        throw new IllegalArgumentException("Unsupported Requantize tensor structure")
    }
  requantize(io.in, io.out)
}