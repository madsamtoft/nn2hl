package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class TanhTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Tanh"

  val repetitions = 24
  val randomConfigurations = 6

  val minValue = -(1 << (activationBitWidth - 1))
  val maxValue = (1 << (activationBitWidth - 1)) - 1

  // shape, inputScale, outputScale, inputZeroPoint, outputZeroPoint
  val fixedConfigurations = Seq(
    (Seq(1),       0.5457602143287659, 0.007843113504350185, 0, 0),
    (Seq(10),      0.1,                1.0 / 127.0,          0, 0),
    (Seq(2, 3),    0.05,               1.0 / 127.0,          0, 0),
    (Seq(2, 3, 4), 0.1,                1.0 / 127.0,          0, 0),
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val dimensions = randomInt(1, 4)
      val shape = Seq.fill(dimensions)(randomInt(1, 5))
      (shape, randomDouble(0.01, 1.0), randomDouble(0.005, 0.02), 0, 0)
    }

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case _ => throw new IllegalArgumentException("Unsupported tensor structure")
    }

  for (((shape, inputScale, outputScale, inputZeroPoint, outputZeroPoint), testIndex
       ) <- configurations.zipWithIndex) {

    it should s"apply Tanh to shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Tanh(shape, inputScale, outputScale, inputZeroPoint, outputZeroPoint)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
        val inputs = getElements(dut.io.in)
        val outputs = getElements(dut.io.out)

        assert(inputs.length == shape.product)
        assert(outputs.length == shape.product)

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(shape.product)(randomSigned(activationBitWidth))

          inputs.zip(values).foreach { case (input, value) =>
            input.poke(value.S)
          }

          outputs.zip(values).foreach { case (output, value) =>
            val realInput = (value.toDouble - inputZeroPoint) * inputScale
            val realOutput = math.tanh(realInput)
            val expected = (math.round(realOutput / outputScale).toInt + outputZeroPoint).max(minValue).min(maxValue)

            output.expect(expected.S)
          }
        }
      }
    }
  }

  it should "match Tanh across the complete activation input range" in {
    val inputScale = 0.5457602143287659
    val outputScale = 0.007843113504350185

    test(
      new Tanh(Seq(1), inputScale, outputScale)
    ).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>

      val input = getElements(dut.io.in).head
      val output = getElements(dut.io.out).head

      for (value <- minValue to maxValue) {
        input.poke(value.S)

        val realInput = value.toDouble * inputScale
        val realOutput = math.tanh(realInput)
        val expected = math.round(realOutput / outputScale).toInt.max(minValue).min(maxValue)
        output.expect(expected.S)
      }
    }
  }
}