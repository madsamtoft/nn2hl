package operators.common

import chisel3._

import operators.common.QuantizedMath._

class RequantizeLane(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int,
                     fractionalBits: Int = 32) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)
  require(fractionalBits > 0)

  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))
  private val multiplierWidth = multiplier.bitLength + 1

  require(multiplier > 0, s"Scale $scale is too small to represent")

  val io = IO(new Bundle {
    val in = Input(SInt(inputWidth.W))
    val out = Output(SInt(outputWidth.W))
  })

  val product = io.in * multiplier.S(multiplierWidth.W)
  val rounded = roundFixedSigned(product, fractionalBits)
  val shifted = rounded +& outputZeroPoint.S

  io.out := clampSigned(shifted, outputWidth)
}
