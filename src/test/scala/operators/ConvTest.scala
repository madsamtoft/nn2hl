package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.Files
import topHelper.DataTypes._
import testHelper.TestUtils._
import testHelper.RandomTestUtils._

class ConvTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv"

  val repetitions = 10
  val randomConfigurations = 6

  // input channels, output channels, height, width,
  // kernel, stride, padding, parallelism
  val fixedConfigurations = Seq(
    (1, 1, 3, 4, 2, 1, 0, 1),
    (2, 2, 3, 4, 3, 1, 1, 2),
    (1, 2, 4, 5, 2, 2, 0, 4),
    (1, 1, 1, 1, 1, 1, 0, 8)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val channels = randomInt(1, 3)
      val outputs = randomInt(1, 3)
      val height = randomInt(1, 6)
      val width = randomInt(1, 6)
      val kernel = randomInt(1, math.min(height, width))
      val stride = randomInt(1, kernel)
      val padding = randomInt(0, kernel / 2)
      val parallelism = randomInt(1, 16)

      ( channels, outputs, height, width, kernel, stride, padding, parallelism)
    }

  for (((channels, outputs, height, width, kernel, stride, padding, parallelism), index) <- configurations.zipWithIndex) {
    it should s"match reference for ${channels}x${height}x$width, " + s"$outputs outputs, kernel $kernel, stride $stride, " + s"padding $padding, parallelism=$parallelism - test $index" in {
      // Fixed model parameters
      val weights = Seq.fill(outputs, channels, kernel, kernel)(randomSigned(weightBitWidth))
      val biases = Seq.fill(outputs)(randomSigned(biasBitWidth))
      val weightFile = writeHex(weights.flatten.flatten.flatten, weightBitWidth)
      val biasFile = writeHex(biases, biasBitWidth)

      test(new Conv(channels, outputs, height, width, kernel, stride, padding, parallelism, weightFile.toString, biasFile.toString)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>
        val outH = (height + 2 * padding - kernel) / stride + 1
        val outW = (width + 2 * padding - kernel) / stride + 1

        dut.clock.setTimeout(0)

        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(channels, height, width)(
            randomSigned(activationBitWidth)
          )

          val flatInput = values.flatten.flatten
          val inputBeats =
            (flatInput.length + parallelism - 1) / parallelism

          // --------------------------------------------------------------------------
          // Send input tensor as TensorBeat packets
          // --------------------------------------------------------------------------

          for (beat <- 0 until inputBeats) {
            while (!dut.io.in.ready.peek().litToBoolean) {
              dut.clock.step()
            }

            for (lane <- 0 until parallelism) {
              val flatIndex = beat * parallelism + lane
              val validLane = flatIndex < flatInput.length

              dut.io.in.bits.laneValid(lane).poke(validLane.B)

              if (validLane) {
                dut.io.in.bits.data(lane).poke(flatInput(flatIndex).S)
              } else {
                dut.io.in.bits.data(lane).poke(0.S)
              }
            }

            dut.io.in.bits.last.poke((beat == inputBeats - 1).B)
            dut.io.in.valid.poke(true.B)

            dut.clock.step()

            dut.io.in.valid.poke(false.B)
          }

          // --------------------------------------------------------------------------
          // Software reference in the same flattened output order
          // --------------------------------------------------------------------------

          val outH =
            (height + 2 * padding - kernel) / stride + 1

          val outW =
            (width + 2 * padding - kernel) / stride + 1

          val expectedOutput = for {
            o <- 0 until outputs
            y <- 0 until outH
            x <- 0 until outW
          } yield {
            var expected = biases(o)

            for {
              c <- 0 until channels
              ky <- 0 until kernel
              kx <- 0 until kernel
            } {
              val iy = y * stride + ky - padding
              val ix = x * stride + kx - padding

              if (
                iy >= 0 &&
                  iy < height &&
                  ix >= 0 &&
                  ix < width
              ) {
                expected +=
                  values(c)(iy)(ix) *
                    weights(o)(c)(ky)(kx)
              }
            }

            wrapSigned(expected, accumulatorBitWidth)
          }

          val totalOutputs = expectedOutput.length
          val outputBeats =
            (totalOutputs + parallelism - 1) / parallelism

          val macCycles =
            channels.toLong * kernel.toLong * kernel.toLong

          val maxCycles =
            outputBeats.toLong * (2L * macCycles + 4L) + 100L

          var cycles = 0L

          def expectOutputBeat(beat: Int): Unit = {
            val baseIndex = beat * parallelism

            for (lane <- 0 until parallelism) {
              val flatIndex = baseIndex + lane
              val validLane = flatIndex < totalOutputs

              dut.io.out.bits.laneValid(lane).expect(validLane.B)

              if (validLane) {
                dut.io.out.bits.data(lane)
                  .expect(expectedOutput(flatIndex).S)
              }
            }

            dut.io.out.bits.last
              .expect((beat == outputBeats - 1).B)
          }

          // --------------------------------------------------------------------------
          // Receive output TensorBeat packets
          // --------------------------------------------------------------------------

          for (beat <- 0 until outputBeats) {
            while (
              !dut.io.out.valid.peek().litToBoolean &&
                cycles < maxCycles
            ) {
              dut.clock.step()
              cycles += 1
            }

            assert(
              dut.io.out.valid.peek().litToBoolean,
              s"Conv did not produce output beat $beat " +
                s"within $maxCycles cycles"
            )

            expectOutputBeat(beat)

            if (beat == 0) {
              // Verify that valid and data remain stable under backpressure.
              dut.clock.step(2)
              cycles += 2

              dut.io.out.valid.expect(true.B)
              expectOutputBeat(beat)

              dut.io.out.ready.poke(true.B)
            }

            // Consume the current beat.
            dut.clock.step()
            cycles += 1
          }

          info(
            s"Conv produced $outputBeats output beats " +
              s"in $cycles cycles"
          )

          dut.io.out.ready.poke(false.B)

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }
      Files.deleteIfExists(weightFile)
      Files.deleteIfExists(biasFile)
    }
  }
}