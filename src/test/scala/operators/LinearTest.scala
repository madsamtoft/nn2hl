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
    (1, 1, 1),
    (3, 2, 2),
    (4, 3, 4)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) {
    _ =>(randomInt(1, 16), randomInt(1, 16), randomInt(5, 16))
  }

  for (((inputs, outputs, macCount), index) <- configurations.zipWithIndex) {
    it should s"compute $inputs inputs and $outputs outputs using $macCount MACs - test $index" in {

      test(new Linear(inputs, outputs, macCount)) { dut =>
        dut.clock.setTimeout(0)

        // Initial handshake state
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(inputs)(randomSigned(activationBitWidth))
          val weights = Seq.fill(outputs, inputs)(randomSigned(weightBitWidth))
          val biases = Seq.fill(outputs)(randomSigned(biasBitWidth))

          // Drive data
          for (i <- 0 until inputs) {
            dut.io.in.bits(i).poke(values(i).S)
          }

          for (o <- 0 until outputs) {
            dut.io.bias(o).poke(biases(o).S)
            for (i <- 0 until inputs) {
              dut.io.weights(o)(i).poke(weights(o)(i).S)
            }
          }

          // Input handshake
          dut.io.in.ready.expect(true.B)

          dut.io.in.valid.poke(true.B)
          dut.clock.step()
          dut.io.in.valid.poke(false.B)

          // Wait for output
          val outputBatches = (outputs + macCount - 1) / macCount
          val expectedCycles = 1L + outputBatches.toLong * (inputs.toLong + 2L)
          val maxCycles = expectedCycles + math.max(expectedCycles / 2, 100L)
          var cycles = 1L

          while (!dut.io.out.valid.peek().litToBoolean && cycles < maxCycles) {
            dut.clock.step()
            cycles += 1
          }

          assert(dut.io.out.valid.peek().litToBoolean, s"Linear did not produce output within $maxCycles cycles " + s"(expected $expectedCycles)")

          // ------------------------------------------------------------
          // Check output
          // ------------------------------------------------------------

          for (o <- 0 until outputs) {
            val sum = biases(o) + values.zip(weights(o)).map {
              case (value, weight) => value * weight
            }.sum

            val expected = wrapSigned(sum, accumulatorBitWidth)
            dut.io.out.bits(o).expect(expected.S)
          }

          // Output handshake
          dut.io.out.valid.expect(true.B)

          dut.io.out.ready.poke(true.B)
          dut.clock.step()
          dut.io.out.ready.poke(false.B)

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }
    }
  }
}