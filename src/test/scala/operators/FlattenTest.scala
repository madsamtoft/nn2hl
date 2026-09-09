package operators

import chisel3._
import chiseltest._
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class FlattenTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Flatten"

  val repetitions = 10
  val randomConfigurations = 6

  // channels, height, width
  val fixedConfigurations = Seq(
    (2, 2, 3),
    (1, 1, 1),
    (1, 2, 4),
    (3, 1, 2)
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      (
        randomInt(1, 4),
        randomInt(1, 6),
        randomInt(1, 6)
      )
    }

  for (((channels, height, width), testIndex) <- configurations.zipWithIndex) {

    it should
      s"flatten ${channels}x${height}x$width in channel, row, column order - test $testIndex" in {

      test(
        new Flatten(channels, height, width)
      ) { dut =>

        val numElements = channels * height * width

        for (_ <- 0 until repetitions) {

          val values =
            Array.fill(channels, height, width)(
              randomSigned(activationBitWidth)
            )

          // Drive input tensor
          for {
            c <- 0 until channels
            h <- 0 until height
            w <- 0 until width
          } {
            dut.io.in(c)(h)(w).poke(
              values(c)(h)(w).S
            )
          }

          // Check flattened output
          for {
            c <- 0 until channels
            h <- 0 until height
            w <- 0 until width
          } {

            val index =
              c * height * width +
                h * width +
                w

            dut.io.out(index).expect(
              values(c)(h)(w).S
            )
          }

          assert(dut.io.out.length == numElements)
        }
      }
    }
  }
}