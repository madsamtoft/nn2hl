package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class ReLuTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "ReLu"

  val repetitions = 24
  val randomConfigurations = 5

  // Tensor shapes
  val fixedConfigurations = Seq(
    Seq(1),
    Seq(4),
    Seq(2, 3),
    Seq(2, 3, 4),
    Seq(1, 8, 26, 26)
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val dimensions = randomInt(1, 4)
      Seq.fill(dimensions)(randomInt(1, 5))
    }

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt =>
        Seq(value)

      case vec: Vec[_] =>
        vec.getElements.flatMap(getElements)

      case _ =>
        throw new IllegalArgumentException(
          "Unsupported tensor structure"
        )
    }

  for ((shape, testIndex) <- configurations.zipWithIndex) {

    it should s"apply ReLU to shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new ReLu(shape)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
        ) { dut =>

        val inputs = getElements(dut.io.in)
        val outputs = getElements(dut.io.out)

        assert(inputs.length == shape.product)
        assert(outputs.length == shape.product)

        for (_ <- 0 until repetitions) {

          val values = Seq.fill(shape.product)(randomSigned(accumulatorBitWidth))

          inputs.zip(values).foreach { case (input, value) =>
              input.poke(value.S)
            }

          outputs.zip(values).foreach { case (output, value) =>
              val expected = value.max(BigInt(0))
              output.expect(expected.S)
            }
        }
      }
    }
  }
}