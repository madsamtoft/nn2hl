package operators.common

import chisel3._

import config.NumericalPrecision
import interfaces.StreamPort
import operators.common.QuantizedMath._

class RequantizeLane(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int,
                     fractionalBits: Int = NumericalPrecision.Default.requantizeFractionalBits,
                     inputZeroPoint: Int = 0) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)
  require(fractionalBits >= 2)

  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))
  private val multiplierWidth = multiplier.bitLength + 1

  require(multiplier > 0, s"Scale $scale is too small to represent")

  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(SInt(inputWidth.W)))
    val out = new StreamPort(SInt(outputWidth.W))
  })

  private val centered = if (inputZeroPoint == 0) io.in.bits else io.in.bits -& inputZeroPoint.S
  val product = centered * multiplier.S(multiplierWidth.W)

  // Retain the integer part and the exact rounding decisions only
  private val extendedProduct = product.pad(math.max(product.getWidth, fractionalBits + 1))
  private val integerPart = (extendedProduct >> fractionalBits).asSInt
  private val guard = extendedProduct(fractionalBits - 1)
  private val sticky = extendedProduct(fractionalBits - 2, 0).orR
  private val integerReg = Reg(chiselTypeOf(integerPart))
  private val roundUpReg = Reg(Bool())
  val validReg = RegInit(false.B)

  io.in.ready := !validReg || io.out.ready

  when(io.in.ready) {
    validReg := io.in.valid

    when(io.in.valid) {
      integerReg := integerPart
      roundUpReg := guard && (sticky || integerPart(0))
    }
  }

  val rounded = integerReg +& Mux(roundUpReg, 1.S, 0.S)
  val shifted = rounded +& outputZeroPoint.S

  io.out.bits := clampSigned(shifted, outputWidth)
  io.out.valid := validReg
}
