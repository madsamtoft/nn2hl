package operators

import chisel3._
import chiseltest._

import org.scalatest.flatspec.AnyFlatSpec

import topHelper.DataTypes._
import testHelper.TestUtils._
import testHelper.RandomTestUtils._

class ConvTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Conv"

  val repetitions = 10
  val randomConfigurations = 6

  // channels, output channels, height, width, kernel, stride, padding
  val fixedConfigurations = Seq(
    (1, 1, 3, 4, 2, 1, 0, 1),
    (2, 2, 3, 4, 3, 1, 1, 2),
    (1, 2, 4, 5, 2, 2, 0, 4),
    (1, 1, 1, 1, 1, 1, 0, 8)
  )

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val channels = randomInt(1, 3)
      val outputs = randomInt(1, 3)

      val height = randomInt(1, 6)
      val width = randomInt(1, 6)

      val kernel = randomInt(1, math.min(height, width))
      val stride = randomInt(1, kernel)
      val padding = randomInt(0, kernel / 2)

      val operatorMacs = randomInt(5, 16)

      (channels, outputs, height, width, kernel, stride, padding, operatorMacs)
    }

  for (((channels, outputs, height, width, kernel, stride, padding, operatorMacs), index) <- configurations.zipWithIndex) {
    it should
      s"match reference for ${channels}x${height}x$width, " +
        s"$outputs outputs, kernel $kernel, stride $stride, " +
        s"padding $padding, MACs $operatorMacs - test $index" in {

      test(new Conv(channels, outputs, height, width, kernel, stride, padding, operatorMacs)
      ) { dut =>

        val outH = (height + 2 * padding - kernel) / stride + 1
        val outW = (width + 2 * padding - kernel) / stride + 1

        dut.clock.setTimeout(0)

        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Array.fill(channels, height, width)(randomSigned(activationBitWidth))
          val weights = Array.fill(outputs, channels, kernel, kernel)(randomSigned(weightBitWidth))
          val biases = Array.fill(outputs)(randomSigned(biasBitWidth))

          // Drive input tensor
          for {c <- 0 until channels; y <- 0 until height; x <- 0 until width} {
            dut.io.in.bits(c)(y)(x).poke(values(c)(y)(x).S)
          }

          // Drive weights and biases
          for (o <- 0 until outputs) {
            dut.io.bias(o).poke(biases(o).S)
            for {c <- 0 until channels; ky <- 0 until kernel; kx <- 0 until kernel} {
              dut.io.weights(o)(c)(ky)(kx).poke(weights(o)(c)(ky)(kx).S)
            }
          }

          // --------------------------------------------------------------------------
          // Send input
          // --------------------------------------------------------------------------

          dut.io.in.ready.expect(true.B)
          dut.io.in.valid.poke(true.B)

          dut.clock.step()

          dut.io.in.valid.poke(false.B)

          // --------------------------------------------------------------------------
          // Wait for output
          // --------------------------------------------------------------------------

          val totalOutputs = outputs * outH * outW
          val outputBatches = (totalOutputs + operatorMacs - 1) / operatorMacs
          val expectedCycles = 1L + outputBatches.toLong * (channels.toLong * kernel * kernel + 2L)
          val maxCycles = expectedCycles + math.max(expectedCycles / 2, 100L)
          var cycles = 1L

          while (!dut.io.out.valid.peek().litToBoolean && cycles < maxCycles) {
            dut.clock.step()
            cycles += 1
          }

          assert(dut.io.out.valid.peek().litToBoolean, s"Conv did not produce valid output within $maxCycles cycles " + s"(expected $expectedCycles)")
          info(s"Conv produced valid output in $cycles cycles " + s"(expected $expectedCycles)")

          // Check output tensor
          for {o <- 0 until outputs; y <- 0 until outH; x <- 0 until outW
          } {

            var expected = biases(o)

            for {c <- 0 until channels; ky <- 0 until kernel; kx <- 0 until kernel} {
              val iy = y * stride + ky - padding
              val ix = x * stride + kx - padding

              if (iy >= 0 && iy < height && ix >= 0 && ix < width) {
                expected += values(c)(iy)(ix) * weights(o)(c)(ky)(kx)
              }
            }
            val wrappedExpected = wrapSigned(expected, accumulatorBitWidth)

            dut.io.out.bits(o)(y)(x).expect(wrappedExpected.S)
          }
          // Conv must keep valid asserted until the consumer accepts it
          dut.io.out.valid.expect(true.B)

          // Accept output
          dut.io.out.ready.poke(true.B)
          dut.clock.step()

          // Transaction has completed
          dut.io.out.ready.poke(false.B)

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }
    }
  }
}