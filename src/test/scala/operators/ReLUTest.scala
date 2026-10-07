package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec

import testutil.RandomTestUtils._
import testutil.TestUtils._
import config.HardwareConfig._

class ReLUTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "ReLU"

  val repetitions = 24
  val randomConfigurations = 5

  // Tensor shape and stream parallelism
  val fixedConfigurations = Seq(
    (Seq(1), 1),
    (Seq(4), 3),
    (Seq(2, 3), 4),
    (Seq(2, 3, 4), 5),
    (Seq(1, 8, 26, 26), 8)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    (Seq.fill(dimensions)(randomInt(1, 5)), randomInt(1, 16))
  }

  for (((shape, parallelism), testIndex) <- configurations.zipWithIndex) {
    it should s"apply ReLU to shape ${shape.mkString("[", ", ", "]")} with parallelism $parallelism - test $testIndex" in {
      test(new ReLU(parallelism, accumulatorBitWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(shape.product)(randomSigned(accumulatorBitWidth))
          val expected = values.map(_.max(BigInt(0)))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, expected,
            s"ReLU shape ${shape.mkString("[", ", ", "]")}")
        }
      }
    }
  }
}
