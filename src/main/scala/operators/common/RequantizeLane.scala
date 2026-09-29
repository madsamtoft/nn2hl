package operators.common

import chisel3._

import interfaces.StreamPort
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
    val in = Flipped(new StreamPort(SInt(inputWidth.W)))
    val out = new StreamPort(SInt(outputWidth.W))
  })

  val product = io.in.bits * multiplier.S(multiplierWidth.W)

  val productReg = Reg(chiselTypeOf(product))
  val validReg = RegInit(false.B)

  io.in.ready := !validReg || io.out.ready

  when(io.in.ready) {
    validReg := io.in.valid

    when(io.in.valid) {
      productReg := product
    }
  }

  val rounded = roundFixedSigned(productReg, fractionalBits)
  val shifted = rounded +& outputZeroPoint.S

  io.out.bits := clampSigned(shifted, outputWidth)
  io.out.valid := validReg
}