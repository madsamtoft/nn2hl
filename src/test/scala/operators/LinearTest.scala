package operators

import chisel3._
import chiseltest._

import org.scalatest.flatspec.AnyFlatSpec

import topHelper.DataTypes._
import testHelper.TestUtils._
import testHelper.RandomTestUtils._

class LinearTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Linear"

  val repetitions = 10
  val randomConfigurations = 7

  val fixedConfigurations = Seq(
    (1, 1),
    (3, 2),
    (4, 3)
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      (randomInt(1, 16), randomInt(1, 16))
    }

  for (((inputs, outputs), index) <- configurations.zipWithIndex) {
    it should s"compute $inputs inputs and $outputs outputs - test $index" in {
      test(new Linear(inputs, outputs)) { dut =>
        for (_ <- 0 until repetitions) {
          val values = Seq.fill(inputs)(randomSigned(activationBitWidth))
          val weights = Seq.fill(outputs, inputs)(randomSigned(weightBitWidth))
          val biases = Seq.fill(outputs)(randomSigned(biasBitWidth))

          for (i <- 0 until inputs) {
            dut.io.in(i).poke(values(i).S)
          }

          for (o <- 0 until outputs) {
            dut.io.bias(o).poke(biases(o).S)

            for (i <- 0 until inputs) {
              dut.io.weights(o)(i).poke(weights(o)(i).S)
            }
          }

          for (o <- 0 until outputs) {
            val sum = biases(o) + values.zip(weights(o)).map { case (value, weight) => value * weight }.sum
            val expected = wrapSigned(sum, accumulatorBitWidth)
            dut.io.out(o).expect(expected.S)
          }
        }
      }
    }
  }
}