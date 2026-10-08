package operators.common

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import testutil.RandomTestUtils._
import config.HardwareConfig._

class MACTest extends AnyFlatSpec with ChiselScalatestTester {
  private val dataWidth = activationBitWidth
  private val accWidth = accumulatorBitWidth

  it should "compute MAC operation correctly" in {
    test(new MAC(dataWidth, accWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>
      val repetitions = 10
      for (_ <- 0 until repetitions) {
        val x = randomSigned(dataWidth)
        val y = randomSigned(dataWidth)

        dut.io.xInput.poke(x.S)
        dut.io.yInput.poke(y.S)

        // Start a new accumulation with this product
        dut.io.first.poke(true.B)
        dut.io.enable.poke(true.B)

        dut.clock.step()

        dut.io.result.expect((x * y).S)
      }
    }
  }

  it should "start a new accumulation when first is high" in {
    test(new MAC(dataWidth, accWidth)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      val x1 = randomSigned(dataWidth)
      val y1 = randomSigned(dataWidth)
      val x2 = randomSigned(dataWidth)
      val y2 = randomSigned(dataWidth)

      // First accumulation
      dut.io.xInput.poke(x1.S)
      dut.io.yInput.poke(y1.S)
      dut.io.first.poke(true.B)
      dut.io.enable.poke(true.B)

      dut.clock.step()

      dut.io.result.expect((x1 * y1).S)

      // Start a completely new accumulation
      dut.io.xInput.poke(x2.S)
      dut.io.yInput.poke(y2.S)
      dut.io.first.poke(true.B)
      dut.io.enable.poke(true.B)

      dut.clock.step()

      // Previous result must have been replaced
      dut.io.result.expect((x2 * y2).S)
    }
  }

  it should "not update the accumulator when enable is low" in {
    test(new MAC(dataWidth, accWidth)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      val x1 = randomSigned(dataWidth)
      val y1 = randomSigned(dataWidth)

      // Put a known value into the accumulator
      dut.io.xInput.poke(x1.S)
      dut.io.yInput.poke(y1.S)
      dut.io.first.poke(true.B)
      dut.io.enable.poke(true.B)

      dut.clock.step()

      val expected = x1 * y1
      dut.io.result.expect(expected.S)

      // Change inputs but disable the MAC
      val x2 = randomSigned(dataWidth)
      val y2 = randomSigned(dataWidth)

      dut.io.xInput.poke(x2.S)
      dut.io.yInput.poke(y2.S)
      dut.io.first.poke(false.B)
      dut.io.enable.poke(false.B)
      dut.clock.step()

      // Accumulator must be unchanged
      dut.io.result.expect(expected.S)
    }
  }

  it should "accumulate the result correctly over multiple cycles" in {
    test(new MAC(dataWidth, accWidth)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      val repetitions = 5
      var accumulatedResult = BigInt(0)

      for (index <- 0 until repetitions) {
        val x = randomSigned(dataWidth)
        val y = randomSigned(dataWidth)

        val product = x * y

        dut.io.xInput.poke(x.S)
        dut.io.yInput.poke(y.S)
        dut.io.enable.poke(true.B)

        // First product initializes the accumulator.
        // Remaining products accumulate.
        dut.io.first.poke((index == 0).B)

        dut.clock.step()

        accumulatedResult += product
        dut.io.result.expect(accumulatedResult.S)
      }
    }
  }
}
