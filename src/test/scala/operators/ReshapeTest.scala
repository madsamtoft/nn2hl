package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils._
import testutil.TestUtils._
import config.HardwareConfig._

class ReshapeTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Reshape"

  val repetitions = 10
  val randomConfigurations = 6

  // input shape, output shape, parallelism
  val fixedConfigurations = Seq(
    (Seq(2, 3), Seq(6), 4),
    (Seq(1), Seq(1), 3),
    (Seq(2, 2, 3), Seq(4, 3), 5),
    (Seq(3, 4), Seq(2, 2, 3), 7),
    (Seq(2, 3, 4), Seq(6, 4), 8)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val a = randomInt(1, 4)
    val b = randomInt(1, 5)
    val c = randomInt(1, 5)
    (Seq(a, b, c), Seq(a * b, c), randomInt(1, 16))
  }

  for (((inputShape, outputShape, parallelism), testIndex) <- configurations.zipWithIndex) {
    it should s"reshape ${inputShape.mkString("x")} to ${outputShape.mkString("x")} with parallelism $parallelism - test $testIndex" in {
      require(inputShape.product == outputShape.product)

      test(new Reshape(parallelism, activationBitWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(inputShape.product)(randomSigned(activationBitWidth))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, values,
            s"Reshape ${inputShape.mkString("x")} to ${outputShape.mkString("x")}")
        }
      }
    }
  }
}
