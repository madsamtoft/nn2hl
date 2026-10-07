package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import testutil.RandomTestUtils._
import testutil.TestUtils._
import config.HardwareConfig._

class FlattenTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Flatten"

  val repetitions = 10
  val randomConfigurations = 6

  // channels, height, width, parallelism
  val fixedConfigurations = Seq(
    (2, 2, 3, 5),
    (1, 1, 1, 4),
    (1, 2, 4, 3),
    (3, 1, 2, 2)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    (randomInt(1, 4), randomInt(1, 6), randomInt(1, 6), randomInt(1, 16))
  }

  for (((channels, height, width, parallelism), testIndex) <- configurations.zipWithIndex) {
    it should s"preserve ${channels}x${height}x$width row-major order with parallelism $parallelism - test $testIndex" in {
      test(new Flatten(parallelism, activationBitWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(channels * height * width)(randomSigned(activationBitWidth))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, values,
            s"Flatten ${channels}x${height}x$width")
        }
      }
    }
  }
}
