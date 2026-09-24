package operators.operatorHelper

import chisel3._

object QuantizedMath {
  def signedMinimum(width: Int): BigInt = {
    require(width > 0)
    -(BigInt(1) << (width - 1))
  }

  def signedMaximum(width: Int): BigInt = {
    require(width > 0)
    (BigInt(1) << (width - 1)) - 1
  }

  /** Rounds a signed fixed-point value to the nearest integer, with ties to even. */
  def roundFixedSigned(value: SInt, fractionalBits: Int): SInt = {
    require(fractionalBits >= 2)
    val integerPart = (value >> fractionalBits).asSInt
    val guard = value(fractionalBits - 1)
    val sticky = value(fractionalBits - 2, 0).orR
    val roundUp = guard && (sticky || integerPart(0))
    integerPart +& Mux(roundUp, 1.S, 0.S)
  }

  /** Divides unsigned integers and rounds to the nearest integer, with ties to even. */
  def divideRoundEven(numerator: UInt, denominator: UInt): UInt = {
    val quotient = numerator / denominator
    val remainder = numerator % denominator
    val twiceRemainder = remainder << 1
    val roundUp = twiceRemainder.asUInt > denominator || (twiceRemainder === denominator && quotient(0))
    quotient +& roundUp.asUInt
  }

  def clampSigned(value: SInt, width: Int): SInt = {
    val minimum = signedMinimum(width)
    val maximum = signedMaximum(width)
    val result = Wire(SInt(width.W))
    when(value < minimum.S) {
      result := minimum.S
    }.elsewhen(value > maximum.S) {
      result := maximum.S
    }.otherwise {
      result := value
    }
    result
  }
}
