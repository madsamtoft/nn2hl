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
