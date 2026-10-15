package operators
import firrtl.options.TargetDirAnnotation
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

  // channels, height, width
  val fixedConfigurations = Seq(
    (2, 2, 3),
    (1, 1, 1),
    (1, 2, 4),
    (3, 1, 2)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    (randomInt(1, 4), randomInt(1, 6), randomInt(1, 6))
  }

  for (((channels, height, width), testIndex) <- configurations.zipWithIndex) {
    it should s"preserve ${channels}x${height}x$width row-major order - test $testIndex" in {
      test(new Flatten(activationBitWidth))
        .withAnnotations(
          testutil.SimulationBackend.select(Seq(
            WriteVcdAnnotation,
            VerilatorBackendAnnotation
          )) ++ Seq(
            TargetDirAnnotation(
              s"test_run_dir/Flatten/test_${testIndex}_${channels}x${height}x${width}"
            )
          )
        ) { dut =>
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
