package operators

import chisel3._
import chiseltest._

import org.scalatest.flatspec.AnyFlatSpec

import testutil.TestUtils._
import testutil.RandomTestUtils._
import operators.common.MemoryHarness.SoftmaxMemoryHarness

class SoftmaxTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Softmax"

  val repetitions = 10
  val randomConfigurations = 6

  val inputWidth = 8
  val outputWidth = 8
  val fractionalBits = 24

  // numElements, parallelism, inputScale, outputScale, outputZeroPoint
  val fixedConfigurations = Seq(
    (1, 1, 0.1, 1.0 / 127.0, 0),
    (4, 1, 0.1, 1.0 / 127.0, 0),
    (10, 1, 0.05, 1.0 / 127.0, 0),
    (13, 1, 0.02, 1.0 / 127.0, 0)
  )

  val scales = Seq(0.01, 0.02, 0.05, 0.1)

  val configurations =
    fixedConfigurations ++
      Seq.tabulate(randomConfigurations) { _ =>
        (
          randomInt(1, 32),
          1, // Sequential tensor memory uses one value per cycle.
          scales(randomInt(0, scales.length - 1)),
          1.0 / 127.0,
          0
        )
      }



  private def referenceSoftMax(values: Seq[BigInt], inputScale: Double, outputScale: Double,
                               outputZeroPoint: Int): Seq[BigInt] = {
    val fixedOne = BigInt(1) << fractionalBits
    val probabilityLevels = BigInt(math.round(1.0 / outputScale))
    val maximum = values.max
    val exponentials = values.map { value =>
      val difference = maximum - value
      val exponential = math.exp(-difference.toDouble * inputScale)
      BigInt(math.round(exponential * fixedOne.toDouble))
    }

    val normalizationSum = exponentials.sum

    require(normalizationSum > 0, "Softmax normalization sum must be positive")

    exponentials.map { exponential =>
      val numerator = exponential * probabilityLevels
      val normalized = divideRoundEven(numerator, normalizationSum)
      clampSigned(normalized + outputZeroPoint, outputWidth)
    }
  }


  for (((numElements, parallelism, inputScale, outputScale, outputZeroPoint), index) <- configurations.zipWithIndex) {
    it should s"match reference for $numElements numElements, parallelism=$parallelism - test $index" in {
      test(new SoftmaxMemoryHarness(Seq(numElements), 0, parallelism, inputWidth, outputWidth, inputScale, outputScale,
        outputZeroPoint, fractionalBits)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      )
      )) { dut =>
        dut.clock.setTimeout(0)

        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)

        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(numElements)(randomSigned(inputWidth))
          val expected = referenceSoftMax(values, inputScale, outputScale, outputZeroPoint)
          sendTensor(dut.clock, dut.io.in, values)
          val transfers = tensorTransferCount(numElements, parallelism)

          /*
           * Softmax performs:
           *
           * max pass:     5 cycles / conflict-free transfer (including request and response registers)
           * exp pass:     5 cycles / conflict-free transfer (including request and response registers)
           * emit pass:    read/compute/output overhead + numeratorWidth cycles for DivideRoundEven
           *
           * Add additional margin for memory availability and backpressure.
           */
          val probabilityWidth = math.max(1, BigInt(math.round(1.0 / outputScale)).bitLength)
          val numeratorWidth = fractionalBits + 1 + probabilityWidth
          val maxCycles = transfers.toLong * (numeratorWidth + 20L) + 100L
          val cycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, s"Softmax with $numElements numElements and parallelism $parallelism")
          info(s"Softmax produced $transfers output transfers in $cycles cycles")
          dut.io.out.valid.expect(false.B)

          // Softmax Output
          dut.io.in.ready.expect(true.B)
        }
      }
    }
  }
}
