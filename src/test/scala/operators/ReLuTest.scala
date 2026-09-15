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
  val randomConfigurations = 6

  // Tensor shapes
  val fixedConfigurations = Seq(
    Seq(1),
    Seq(4),
    Seq(2, 3),
    Seq(1, 8, 26, 26)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val dimensions = randomInt(1, 4)
      Seq.fill(dimensions)(randomInt(1, 8))
    }

  for ((shape, testIndex) <- configurations.zipWithIndex) {

    val elements = shape.product

    it should s"apply ReLU to shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new ReLu(shape)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
        ) { dut =>

        for (_ <- 0 until repetitions) {

          val values = Seq.fill(elements)(randomSigned(accumulatorBitWidth))

          // Drive inputs
          for (i <- 0 until elements) {
            dut.io.in(i).poke(values(i).S)
          }

          // Check outputs
          for (i <- 0 until elements) {
            val expected = values(i).max(BigInt(0))
            dut.io.out(i).expect(expected.S)
          }
        }
      }
    }
  }
}