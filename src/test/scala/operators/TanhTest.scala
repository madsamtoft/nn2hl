package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec

import testutil.RandomTestUtils._
import testutil.TestUtils._
import config.HardwareConfig._

class TanhTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Tanh"

  val repetitions = 24
  val randomConfigurations = 6

  val minValue = -(1 << (activationBitWidth - 1))
  val maxValue = (1 << (activationBitWidth - 1)) - 1

  // shape, inputScale, outputScale, inputZeroPoint, outputZeroPoint
  val fixedConfigurations = Seq(
    (Seq(1),       0.5457602143287659, 0.007843113504350185, 0, 0),
    (Seq(10),      0.1,                1.0 / 127.0,          0, 0),
    (Seq(2, 3),    0.05,               1.0 / 127.0,          0, 0),
    (Seq(2, 3, 4), 0.1,                1.0 / 127.0,          0, 0)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    val shape = Seq.fill(dimensions)(randomInt(1, 5))
    (shape, randomDouble(0.01, 1.0), randomDouble(0.005, 0.02), 0, 0)
  }

  private def reference(value: BigInt, inputScale: Double, outputScale: Double,
                        inputZeroPoint: Int, outputZeroPoint: Int): BigInt = {
    val realInput = (value.toDouble - inputZeroPoint) * inputScale
    val realOutput = math.tanh(realInput)
    BigInt((math.round(realOutput / outputScale).toInt + outputZeroPoint).max(minValue).min(maxValue))
  }

  for (((shape, inputScale, outputScale, inputZeroPoint, outputZeroPoint), testIndex)
         <- configurations.zipWithIndex) {
    it should s"apply Tanh to shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Tanh(activationBitWidth, activationBitWidth, inputScale, outputScale, inputZeroPoint, outputZeroPoint)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(shape.product)(randomSigned(activationBitWidth))
          val expected = values.map(reference(_, inputScale, outputScale, inputZeroPoint, outputZeroPoint))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, expected,
            s"Tanh shape ${shape.mkString("[", ", ", "]")}")
        }
      }
    }
  }

  it should "match Tanh across the complete activation input range" in {
    val inputScale = 0.5457602143287659
    val outputScale = 0.007843113504350185

    test(new Tanh(activationBitWidth, activationBitWidth, inputScale, outputScale)
    ).withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation)
    )) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      val values = (minValue to maxValue).map(BigInt(_))
      val expected = values.map(reference(_, inputScale, outputScale, 0, 0))
      transferTensor(dut.clock, dut.io.in, dut.io.out, values, expected, "Complete Tanh input range")
      testutil.ScalarStreamChecks.heldRegisteredTransfers(dut.clock, dut.io.in, dut.io.out,
        values, expected, "Tanh registered output")
    }
  }
}
