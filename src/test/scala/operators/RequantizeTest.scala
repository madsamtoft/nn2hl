package operators

import chisel3._
import chiseltest._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class RequantizeTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Requantize"

  val repetitions = 200

  // shape, inputWidth, outputWidth, scale, outputZeroPoint
  val configurations = Seq(
    (Seq(1),          32, 8, 0.003081979585335545, 0),
    (Seq(10),         32, 8, 0.0002901242775900826, 0),
    (Seq(2, 3),       32, 8, 0.01, 0),
    (Seq(2, 3, 4),    32, 8, 0.005, 0),
    (Seq(4, 4),       16, 8, 0.1, 5)
  )

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case _ => throw new IllegalArgumentException("Unsupported tensor structure")
    }

  private def reference(
                         value: BigInt,
                         outputWidth: Int,
                         scale: Double,
                         outputZeroPoint: Int
                       ): BigInt = {

    val fractionalBits = 30

    val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))
    val product = value * multiplier
    val half = BigInt(1) << (fractionalBits - 1)
    val rounded = product + half
    val shifted = rounded >> fractionalBits
    val shiftedZeroPoint = shifted + outputZeroPoint
    val minValue = -(BigInt(1) << (outputWidth - 1))
    val maxValue = (BigInt(1) << (outputWidth - 1)) - 1

    shiftedZeroPoint.max(minValue).min(maxValue)
  }

  for (((shape, inputWidth, outputWidth, scale, outputZeroPoint), testIndex)
         <- configurations.zipWithIndex) {
    it should s"requantize shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Requantize(shape, inputWidth, outputWidth, scale, outputZeroPoint)) { dut =>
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

          val expected =
            reference(
              value,
              outputWidth,
              scale,
              outputZeroPoint
            )

          outputs.foreach(_.expect(expected.S))
        }

        // ================================================================
        // Random tests
        // ================================================================

        for (_ <- 0 until repetitions) {

          val values = Seq.fill(shape.product)(randomSigned(inputWidth))

          inputs.zip(values).foreach { case (input, value) => input.poke(value.S)}

          outputs.zip(values).foreach { case (output, value) =>
            val expected = reference(value, outputWidth, scale, outputZeroPoint)
            output.expect(expected.S)
          }
        }
      }
    }
  }
}