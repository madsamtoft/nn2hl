package operators.operatorHelper

object TanhLUT {

  def generate(
                inputBitWidth: Int,
                outputBitWidth: Int,
                inputScale: Double,
                outputScale: Double,
                inputZeroPoint: Int = 0,
                outputZeroPoint: Int = 0
              ): Seq[Int] = {

    val minInput = -(1 << (inputBitWidth - 1))
    val maxInput = (1 << (inputBitWidth - 1)) - 1

    val minOutput = -(1 << (outputBitWidth - 1))
    val maxOutput = (1 << (outputBitWidth - 1)) - 1

    (minInput to maxInput).map { input =>
      val realInput =
        (input - inputZeroPoint) * inputScale

      val realOutput =
        math.tanh(realInput)

      val quantizedOutput =
        math.round(realOutput / outputScale).toInt + outputZeroPoint

      quantizedOutput
        .max(minOutput)
        .min(maxOutput)
    }
  }
}