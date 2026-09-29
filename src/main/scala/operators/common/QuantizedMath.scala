package operators.common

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

  // ---------------------------------------------------------------------------
  // LUT generation
  // ---------------------------------------------------------------------------

  def generateTanh(inputBitWidth: Int, outputBitWidth: Int, inputScale: Double, outputScale: Double,
                   inputZeroPoint: Int = 0, outputZeroPoint: Int = 0): Seq[Int] = {
    val minInput = -(1 << (inputBitWidth - 1))
    val maxInput = (1 << (inputBitWidth - 1)) - 1
    val minOutput = -(1 << (outputBitWidth - 1))
    val maxOutput = (1 << (outputBitWidth - 1)) - 1
    (minInput to maxInput).map { input =>
      val realInput = (input - inputZeroPoint) * inputScale
      val realOutput = math.tanh(realInput)
      val quantizedOutput = math.round(realOutput / outputScale).toInt + outputZeroPoint
      quantizedOutput.max(minOutput).min(maxOutput)
    }
  }

  def generateExponential(inputBitWidth: Int, inputScale: Double, fractionalBits: Int): Seq[BigInt] = {
    require(inputBitWidth > 0)
    require(inputScale > 0.0)
    require(fractionalBits > 0)

    val tableSize = 1 << inputBitWidth
    val fixedOne = BigInt(1) << fractionalBits

    (0 until tableSize).map { difference =>
      val exponential = math.exp(-difference.toDouble * inputScale)
      BigInt(math.round(exponential * fixedOne.toDouble))
    }
  }

}
