package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import testHelper.RandomTestUtils._
import testHelper.TestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class RequantizeTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Requantize"

  val repetitions = 200
  val randomConfigurations = 15

  // shape, inputWidth, outputWidth, scale, outputZeroPoint
  val fixedConfigurations = Seq(
    (Seq(1),          32, 8, 0.003081979585335545,  0, 1),
    (Seq(10),         32, 8, 0.0002901242775900826, 0, 2),
    (Seq(2, 3),       32, 8, 0.01,                  0, 3),
    (Seq(2, 3, 4),    32, 8, 0.005,                 0, 4),
    (Seq(4, 4),       16, 8, 0.1,                   5, 5)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    val shape = Seq.fill(dimensions)(randomInt(1, 4))
    val inputWidth = randomInt(8, 32)
    val outputWidth = randomInt(1, 6)
    val scale = randomDouble(0, 1)
    val outputZeroPoint = 0
    val parallelism = randomInt(1, 16)

    (shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism)
  }

  private def reference(value: BigInt, outputWidth: Int, scale: Double, outputZeroPoint: Int): BigInt = {
    val scaled = value.toDouble * scale
    val rounded = BigInt(Math.rint(scaled).toLong)
    val shifted = rounded + outputZeroPoint
    val minValue = -(BigInt(1) << (outputWidth - 1))
    val maxValue = (BigInt(1) << (outputWidth - 1)) - 1
    shifted.max(minValue).min(maxValue)
  }

  private def expectResult(output: SInt, input: BigInt, expected: BigInt, scale: Double, outputZeroPoint: Int,
                           tolerance: BigInt = 1): Unit = {
    val scaled = input.toDouble * scale
    val rounded = Math.rint(scaled)
    val actual = output.peek().litValue
    val difference = (actual - expected).abs

    if (difference == 0) {
      ()
    } else if (difference <= tolerance) {
      info(s"Accepted Requantize deviation: input=$input, scale=$scale, actual=$actual, expected=$expected")
    } else {
      fail(s"Requantize mismatch: input=$input, scale=$scale, actual=$actual, expected=$expected")
    }
  }

  for (((shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism), testIndex)
         <- configurations.zipWithIndex) {
    it should s"requantize shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Requantize(shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>
        val inputs = getElements(dut.io.in)
        val outputs = getElements(dut.io.out)

        assert(inputs.length == shape.product)
        assert(outputs.length == shape.product)

        // ================================================================
        // Edge cases
        // ================================================================

        val minInput = -(BigInt(1) << (inputWidth - 1))
        val maxInput = (BigInt(1) << (inputWidth - 1)) - 1

        val edgeValues = Seq(
          minInput,
          minInput + 1,
          BigInt(-1000000),
          BigInt(-10000),
          BigInt(-1000),
          BigInt(-100),
          BigInt(-10),
          BigInt(-2),
          BigInt(-1),
          BigInt(0),
          BigInt(1),
          BigInt(2),
          BigInt(10),
          BigInt(100),
          BigInt(1000),
          BigInt(10000),
          BigInt(1000000),
          maxInput - 1,
          maxInput
        ).filter(value => value >= minInput && value <= maxInput)

        for (value <- edgeValues) {
          inputs.foreach(_.poke(value.S))
          val expected = reference(value, outputWidth, scale, outputZeroPoint)
          outputs.foreach { output => expectResult(output, value, expected, scale, outputZeroPoint) }
        }

        // ================================================================
        // Random tests
        // ================================================================

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(shape.product)(randomSigned(inputWidth))
          inputs.zip(values).foreach { case (input, value) => input.poke(value.S)}
          outputs.zip(values).foreach { case (output, value) =>
            val expected = reference(value, outputWidth, scale, outputZeroPoint)
            expectResult(output, value, expected, scale, outputZeroPoint)
          }
        }
      }
    }
  }

  it should "exhaustively requantize all signed 8-bit input values" in {
    val shape = Seq(16)
    val inputWidth = 8
    val outputWidth = 8
    val scale = 0.5
    val outputZeroPoint = 0

    test(new Requantize(shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism = 16)) { dut =>
      val inputs = getElements(dut.io.in)
      val outputs = getElements(dut.io.out)

      val minInput = -(BigInt(1) << (inputWidth - 1))
      val maxInput = (BigInt(1) << (inputWidth - 1)) - 1

      val allValues = (minInput to maxInput).toSeq

      allValues.grouped(inputs.length).foreach {
        values =>
          val paddedValues = values.padTo(inputs.length, BigInt(0))

          inputs.zip(paddedValues).foreach {  case (input, value) => input.poke(value.S) }

          outputs.zip(values).foreach {
            case (output, value) =>
              val expected = reference(value, outputWidth, scale, outputZeroPoint)
              expectResult(output, value, expected, scale, outputZeroPoint)
          }
      }
    }
  }
}