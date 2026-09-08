package operators

import chisel3._
import chiseltest._
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class TanhTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Tanh"

  val repetitions = 10
  val randomConfigurations = 7

  val minValue = -(1 << (activationBitWidth - 1))
  val maxValue = (1 << (activationBitWidth - 1)) - 1

  // numElements, inputScale, outputScale, inputZeroPoint, outputZeroPoint
  val fixedConfigurations = Seq(
    (1, 0.5457602143287659, 0.007843113504350185, 0, 0),
    (10, 0.1, 1.0 / 127.0, 0, 0),
    (8, 0.05, 1.0 / 127.0, 0, 0)
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      (
        randomInt(1, 16),
        randomDouble(0.01, 1.0),
        randomDouble(0.005, 0.02),
        0,
        0
      )
    }

  for (
    (
      (numElements, inputScale, outputScale, inputZeroPoint, outputZeroPoint),
      testIndex
    ) <- configurations.zipWithIndex
  ) {

    it should
      s"approximate tanh for $numElements elements with input scale $inputScale - test $testIndex" in {

      test(new Tanh(numElements, inputScale, outputScale, inputZeroPoint, outputZeroPoint)) { dut =>
        for (_ <- 0 until repetitions) {
          val inputs = Seq.fill(numElements)(randomSigned(activationBitWidth))

          // Drive inputs
          for (i <- 0 until numElements) {
            dut.io.in(i).poke(inputs(i).S)
          }

          // Check outputs
          for (i <- 0 until numElements) {

            val realInput = (inputs(i).toDouble - inputZeroPoint.toDouble) * inputScale
            val realOutput = math.tanh(realInput)

            val expected =
              (math.round(realOutput / outputScale).toInt + outputZeroPoint)
                .max(minValue)
                .min(maxValue)

            dut.io.out(i).expect(expected.S)
          }
        }
      }
    }
  }

  it should "match tanh across the complete activation input range" in {

    val inputScale = 0.5457602143287659
    val outputScale = 0.007843113504350185

    test(
      new Tanh(
        1,
        inputScale,
        outputScale
      )
    ) { dut =>

      for (input <- minValue to maxValue) {

        dut.io.in(0).poke(input.S)

        val realInput =
          input * inputScale

        val realOutput =
          math.tanh(realInput)

        val expected =
          math.round(realOutput / outputScale)
            .toInt
            .max(minValue)
            .min(maxValue)

        dut.io.out(0).expect(expected.S)
      }
    }
  }
}