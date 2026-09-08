package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Conv"

  // channels, output channels, height, width, kernel, stride, padding
  val configurations = Seq(
    (1, 1, 3, 4, 2, 1, 0),
    (2, 2, 3, 4, 3, 1, 1),
    (1, 2, 4, 5, 2, 2, 0),
    (1, 1, 1, 1, 1, 1, 0)
  )

  for (
    (channels, outputs, height, width, kernel, stride, padding) <- configurations
  ) {

    it should
      s"match a reference for ${channels}x${height}x$width, " +
        s"kernel $kernel, stride $stride, padding $padding" in {

      test(
        new Conv(
          channels,
          outputs,
          height,
          width,
          kernel,
          bitWidth = 4,
          stride = stride,
          padding = padding,
          biasWidth = 12
        )
      ) { dut =>

        val random = new scala.util.Random(42)

        val outH =
          (height + 2 * padding - kernel) / stride + 1

        val outW =
          (width + 2 * padding - kernel) / stride + 1

        for (frame <- 0 until 4) {

          def operand(): Int =
            frame match {
              case 0 => -8
              case 1 => 7
              case _ => random.nextInt(16) - 8
            }

          val values =
            Array.fill(channels, height, width)(
              operand()
            )

          val weights =
            Array.fill(outputs, channels, kernel, kernel)(
              operand()
            )

          val biases =
            Array.tabulate(outputs) { o =>
              if (frame == 0)
                2047
              else if (frame == 1)
                -2048
              else
                o - 3
            }

          // Drive input tensor
          for {
            c <- 0 until channels
            y <- 0 until height
            x <- 0 until width
          } {
            dut.io.in(c)(y)(x).poke(values(c)(y)(x).S)
          }

          // Drive weights and biases
          for (o <- 0 until outputs) {
            dut.io.bias(o).poke(biases(o).S)
            for {
              c <- 0 until channels
              ky <- 0 until kernel
              kx <- 0 until kernel
            } {
              dut.io.weights(o)(c)(ky)(kx).poke(weights(o)(c)(ky)(kx).S)
            }
          }

          // Check all output elements
          for {
            o <- 0 until outputs
            y <- 0 until outH
            x <- 0 until outW
          } {

            var expected = BigInt(biases(o))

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
                expected += BigInt(values(c)(iy)(ix)) * BigInt(weights(o)(c)(ky)(kx))
              }
            }

            dut.io.out(o)(y)(x).expect(expected.S)
          }
        }
      }
    }
  }
}