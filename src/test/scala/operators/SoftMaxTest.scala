package operators

import chisel3._
import chiseltest._

import org.scalatest.flatspec.AnyFlatSpec

import testHelper.TestUtils._
import testHelper.RandomTestUtils._
import operators.helper.MemoryHarness.SoftMaxMemoryHarness

class SoftMaxTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "SoftMax"

  val repetitions = 10
  val randomConfigurations = 6

  val inputWidth = 8
  val outputWidth = 8
  val fractionalBits = 24

  // numElements, parallelism, inputScale, outputScale, outputZeroPoint
  val fixedConfigurations = Seq(
    (1, 1, 0.1, 1.0 / 127.0, 0),
    (4, 2, 0.1, 1.0 / 127.0, 0),
    (10, 4, 0.05, 1.0 / 127.0, 0),
    (13, 8, 0.02, 1.0 / 127.0, 0)
  )

  val scales = Seq(0.01, 0.02, 0.05, 0.1)

  val configurations =
    fixedConfigurations ++
      Seq.tabulate(randomConfigurations) { _ =>
        (
          randomInt(1, 32),
          randomInt(1, 8),
          scales(randomInt(0, scales.length - 1)),
          1.0 / 127.0,
          0
        )
      }

  private def divideRoundEven(numerator: BigInt, denominator: BigInt): BigInt = {
    require(denominator > 0)

    val quotient = numerator / denominator
    val remainder = numerator % denominator
    val twiceRemainder = remainder * 2

    if (twiceRemainder > denominator) {
      quotient + 1
    } else if (twiceRemainder < denominator) {
      quotient
    } else if (quotient.testBit(0)) {
      quotient + 1
    } else {
      quotient
    }
  }

  private def clampSigned(value: BigInt, width: Int): BigInt = {
    val minimum = -(BigInt(1) << (width - 1))
    val maximum = (BigInt(1) << (width - 1)) - 1

    value.max(minimum).min(maximum)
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

    require(normalizationSum > 0, "SoftMax normalization sum must be positive")

    exponentials.map { exponential =>
      val numerator = exponential * probabilityLevels
      val normalized = divideRoundEven(numerator, normalizationSum)
      clampSigned(normalized + outputZeroPoint, outputWidth)
    }
  }

  for (((numElements, parallelism, inputScale, outputScale, outputZeroPoint), index) <- configurations.zipWithIndex) {
    it should s"match reference for $numElements numElements, parallelism=$parallelism - test $index" in {
      test(new SoftMaxMemoryHarness(numElements, parallelism, inputWidth, outputWidth, inputScale, outputScale,
          outputZeroPoint, fractionalBits)).withAnnotations(Seq(
          WriteVcdAnnotation,
          VerilatorBackendAnnotation
        )
      ) { dut =>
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
           * SoftMax performs:
           *
           * max pass:  2 cycles / transfer
           * exp pass:  2 cycles / transfer
           * emit pass: 3 cycles / transfer
           *
           * Add a generous margin for memory availability and
           * downstream backpressure.
           */
          val maxCycles = transfers.toLong * 8L + 100L

          val cycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles,
              s"SoftMax with $numElements numElements and parallelism $parallelism", stallFirstTransferCycles = 2
          )

          info(s"SoftMax produced $transfers output transfers in $cycles cycles")
          dut.io.out.valid.expect(false.B)

          // SoftMax Output
          dut.io.in.ready.expect(true.B)
        }
      }
    }
  }
}