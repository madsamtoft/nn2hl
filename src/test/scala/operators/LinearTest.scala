package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class LinearTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Linear"

  for ((inputs, outputs, bits, biasBits) <- Seq(
    (3, 2, 8, 32),
    (4, 3, 4, 4),
    (1, 1, 4, 4)
  )) {

    it should s"compute $inputs inputs and $outputs outputs" in {

      test(new Linear(inputs, outputs, bits, biasBits)) { dut =>

        val random = new scala.util.Random(42)

        val min =
          -(1 << (bits - 1))

        val max =
          (1 << (bits - 1)) - 1

        val minBias =
          -(BigInt(1) << (biasBits - 1))

        val maxBias =
          (BigInt(1) << (biasBits - 1)) - 1

        for (frame <- 0 until 24) {

          def operand(): Int =
            frame match {
              case 0 => min
              case 1 => max
              case 2 => 0
              case _ =>
                random.nextInt(1 << bits) + min
            }

          val values =
            Seq.fill(inputs)(operand())

          val weights =
            Seq.fill(outputs, inputs)(operand())

          val biases =
            Seq.tabulate(outputs) { o =>
              if (frame == 0)
                maxBias
              else if (frame == 1)
                minBias
              else
                BigInt(o - frame)
                  .max(minBias)
                  .min(maxBias)
            }

          // Drive inputs
          for (i <- 0 until inputs) {
            dut.io.in(i).poke(values(i).S)
          }

          // Drive weights and biases
          for (o <- 0 until outputs) {

            dut.io.bias(o).poke(biases(o).S)

            for (i <- 0 until inputs) {
              dut.io.weights(o)(i).poke(
                weights(o)(i).S
              )
            }
          }

          // Check results
          for (o <- 0 until outputs) {

            val expected =
              biases(o) +
                values
                  .zip(weights(o))
                  .map {
                    case (value, weight) =>
                      BigInt(value) * BigInt(weight)
                  }
                  .sum

            dut.io.out(o).expect(expected.S)
          }
        }
      }
    }
  }
}