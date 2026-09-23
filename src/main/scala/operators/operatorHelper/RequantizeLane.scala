package operators.operatorHelper

import chisel3._

class RequantizeLane(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  private val fractionalBits = 30
  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))
  private val multiplierWidth = multiplier.bitLength + 1

  require(multiplier > 0, s"Scale $scale is too small to represent")

  private val minValue = -(BigInt(1) << (outputWidth - 1))
  private val maxValue = (BigInt(1) << (outputWidth - 1)) - 1

  val io = IO(new Bundle {
    val in = Input(SInt(inputWidth.W))
    val out = Output(SInt(outputWidth.W))
  })

  val product = io.in * multiplier.S(multiplierWidth.W)
  val integerPart = (product >> fractionalBits).asSInt
  val guard = product(fractionalBits - 1)
  val sticky = product(fractionalBits - 2, 0).orR
  val lsb = integerPart(0)
  val roundUp = guard && (sticky || lsb)
  val rounded = integerPart +& Mux(roundUp, 1.S, 0.S)
  val shifted = rounded +& outputZeroPoint.S

  io.out := Mux(shifted > maxValue.S, maxValue.S(outputWidth.W),
    Mux(shifted < minValue.S, minValue.S(outputWidth.W), shifted)
  )
}
