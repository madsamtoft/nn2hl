package operators

import chisel3._

import topHelper.TensorUtils._

class Requantize(
                  shape: Seq[Int],
                  inputWidth: Int,
                  outputWidth: Int,
                  scale: Double,
                  outputZeroPoint: Int
                ) extends Module {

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

  // ==========================================================================
  // Requantization
  // ==========================================================================

  private def requantize(
                          in: Data,
                          out: Data
                        ): Unit =
    (in, out) match {
      case (inValue: SInt, outValue: SInt) =>
        val product = inValue * multiplier.S(multiplierWidth.W)
        val half = (BigInt(1) << (fractionalBits - 1)).S
        val rounded = product + half
        val shifted = rounded >> fractionalBits
        val shiftedZeroPoint = shifted.asSInt + outputZeroPoint.S
        outValue := Mux(
          shiftedZeroPoint > maxValue.S,
          maxValue.S(outputWidth.W),
          Mux(shiftedZeroPoint < minValue.S, minValue.S(outputWidth.W), shiftedZeroPoint.asSInt)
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