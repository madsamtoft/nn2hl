package operators
import firrtl.options.TargetDirAnnotation
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random
import testutil.TestUtils._
import config.HardwareConfig._

class FlattenTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Flatten"

  private val random = new Random(42)
  private def randomInt(min: Int, max: Int): Int = random.nextInt(max - min + 1) + min
  private def randomSigned(bits: Int): BigInt = BigInt(bits, random) - (BigInt(1) << (bits - 1))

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

  it should "preserve every shape's row-major order and held metadata" in {
    test(new Flatten(activationBitWidth))
      .withAnnotations(
        testutil.SimulationBackend.select(Seq(
          WriteVcdAnnotation,
          VerilatorBackendAnnotation
        )) ++ Seq(
          TargetDirAnnotation(
            "test_run_dir/Flatten/all_shapes"
          )
        )
      ) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      for (((channels, height, width), testIndex) <- configurations.zipWithIndex) {
        val scenario = s"preserve ${channels}x${height}x$width row-major order - test $testIndex"
        info(s"SCENARIO $scenario tensors=$repetitions length=${channels * height * width}")
        for (run <- 0 until repetitions) withClue(s"$scenario repetition=$run: ") {
          val values = Seq.fill(channels * height * width)(randomSigned(activationBitWidth))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, values, scenario)
        }
      }
      info("SCENARIO held nonfinal and final transfers")
      val values = Seq[BigInt](-128, -1, 0, 1, 127)
      testutil.ScalarStreamChecks.heldTransfers(dut.clock, dut.io.in, dut.io.out,
        values, values, "Flatten held metadata")
    }
  }
}
