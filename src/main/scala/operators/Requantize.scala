package operators

import chisel3._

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

  private val numElements = shape.product
  private val fractionalBits = 30
  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))

  require(multiplier > 0, s"Scale $scale is too small to represent")

  private val multiplierWidth = multiplier.bitLength + 1

  private val minValue = -(BigInt(1) << (outputWidth - 1))
  private val maxValue = (BigInt(1) << (outputWidth - 1)) - 1

  val io = IO(new Bundle {
    val in = Input(Vec(numElements, SInt(inputWidth.W)))
    val out = Output(Vec(numElements, SInt(outputWidth.W)))
  })

  for (i <- 0 until numElements) {
    val product = io.in(i) * multiplier.S(multiplierWidth.W)
    val half = (BigInt(1) << (fractionalBits - 1)).S

    val rounded = product + half
    val shifted = rounded >> fractionalBits
    val shiftedZeroPoint = shifted.asSInt + outputZeroPoint.S

    io.out(i) := Mux(
      shiftedZeroPoint > maxValue.S,
      maxValue.S(outputWidth.W),
      Mux(shiftedZeroPoint < minValue.S, minValue.S(outputWidth.W), shiftedZeroPoint.asSInt)
    )
  }
}