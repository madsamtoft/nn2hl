package operators

import chisel3._
import chiseltest._
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class ReLuTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "ReLu"

  val repetitions = 24
  val randomConfigurations = 6

  // number of features
  val fixedConfigurations = Seq(
    1,
    4,
    6,
    10
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      randomInt(1, 16)
    }

  for ((features, testIndex) <- configurations.zipWithIndex) {

    it should s"apply ReLU to $features features - test $testIndex" in {

      test(
        new ReLu(features)
      ) { dut =>

        for (_ <- 0 until repetitions) {

          val values =
            Seq.fill(features)(
              randomSigned(accumulatorBitWidth)
            )

          // Drive inputs
          for (i <- 0 until features) {
            dut.io.in(i).poke(values(i).S)
          }

          // Check outputs
          for (i <- 0 until features) {

            val expected =
              values(i).max(BigInt(0))

            dut.io.out(i).expect(expected.S)
          }
        }
      }
    }
  }
}