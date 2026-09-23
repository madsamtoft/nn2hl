package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.Files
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
    _ => (randomInt(1, 16), randomInt(1, 16), randomInt(1, 16))
  }

  for (((inputs, outputs, parallelism), index) <- configurations.zipWithIndex) {

    it should s"compute $inputs inputs and $outputs outputs with parallelism=$parallelism - test $index" in {

      // ------------------------------------------------------------
      // Fixed model parameters
      // ------------------------------------------------------------

      val weights = Seq.fill(outputs, inputs)(randomSigned(weightBitWidth))
      val biases = Seq.fill(outputs)(randomSigned(biasBitWidth))

      // Flatten [output][input] in the same order used by:
      //
      // address = outputIndex * inFeatures + inFeature
      //
      val weightFile = writeHex(weights.flatten, weightBitWidth)
      val biasFile = writeHex(biases, biasBitWidth)

      test(new Linear(inputs, outputs, parallelism, weightFile.toString, biasFile.toString)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>
        dut.clock.setTimeout(0)

        // Initial handshake state
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          // Random input

          val values = Seq.fill(inputs)(randomSigned(activationBitWidth))

          for (i <- 0 until inputs) {
            dut.io.in.bits(i).poke(values(i).S)
          }

          // Input handshake
          dut.io.in.ready.expect(true.B)
          dut.io.in.valid.poke(true.B)
          dut.clock.step()
          dut.io.in.valid.poke(false.B)

          // ------------------------------------------------------------
          // Wait for output
          // ------------------------------------------------------------

          val outputBatches =
            (outputs + parallelism - 1) / parallelism

          val maxCycles =
            outputBatches * (2 * inputs + 10) + 100

          var cycles = 0

          while (
            !dut.io.out.valid.peek().litToBoolean &&
              cycles < maxCycles
          ) {
            dut.clock.step()
            cycles += 1
          }

          assert(
            dut.io.out.valid.peek().litToBoolean,
            s"Linear did not produce output within $maxCycles cycles"
          )

          // ------------------------------------------------------------
          // Check output
          // ------------------------------------------------------------

          for (o <- 0 until outputs) {

            val sum = biases(o) + values.zip(weights(o)).map {
                case (value, weight) => value * weight}.sum

            val expected =
              wrapSigned(sum, accumulatorBitWidth)

            dut.io.out.bits(o).expect(expected.S)
          }

          // ------------------------------------------------------------
          // Output handshake
          // ------------------------------------------------------------

          dut.io.out.valid.expect(true.B)

          dut.io.out.ready.poke(true.B)
          dut.clock.step()
          dut.io.out.ready.poke(false.B)

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }

      // Optional cleanup
      Files.deleteIfExists(weightFile)
      Files.deleteIfExists(biasFile)
    }
  }
}