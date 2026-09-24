package operators

import chisel3._
import chiseltest._

import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.Files

import topHelper.DataTypes._
import testHelper.TestUtils._
import testHelper.RandomTestUtils._
import operators.helper.MemoryHarness._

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

      test(new LinearMemoryHarness(inputs, outputs, parallelism, weightFile.toString, biasFile.toString)).withAnnotations(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      )) { dut =>
        dut.clock.setTimeout(0)

        // Initial handshake state
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(inputs)(randomSigned(activationBitWidth))
          val expected = for (o <- 0 until outputs) yield {
            val sum = biases(o) + values.zip(weights(o)).map { case (value, weight) => value * weight }.sum
            wrapSigned(sum, accumulatorBitWidth)
          }

          sendTensor(dut.clock, dut.io.in, values)

          val outputBeats = tensorTransferCount(outputs, parallelism)
          val maxCycles = outputBeats.toLong * (2L * inputs + 4L) + 100L
          val cycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles,
            s"Linear with $inputs inputs, $outputs outputs and parallelism $parallelism", stallFirstTransferCycles = 2)

          info(s"Linear produced $outputBeats output beats in $cycles cycles")

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }

      // File cleanup
      Files.deleteIfExists(weightFile)
      Files.deleteIfExists(biasFile)
    }
  }
}
