package operators.common

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import testutil.RandomTestUtils._
import config.HardwareConfig._

class MACTest extends AnyFlatSpec with ChiselScalatestTester {
  private val dataWidth = activationBitWidth
  private val accWidth = accumulatorBitWidth

  for ((operandBits, sumBits) <- Seq((8, 16), (8, 32), (16, 32))) {
    it should s"preserve signed extremes, wrapping, enable and reset for $operandBits/$sumBits" in {
      test(new MAC(operandBits, sumBits)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        val minimum = -(BigInt(1) << (operandBits - 1))
        val maximum = -minimum - 1
        val modulus = BigInt(1) << sumBits
        def signed(value: BigInt): BigInt = {
          val bits = value & (modulus - 1)
          if (bits.testBit(sumBits - 1)) bits - modulus else bits
        }
        var expected = BigInt(0)
        def packet(x: BigInt, y: BigInt, first: Boolean, enable: Boolean): Unit = {
          dut.io.xInput.poke(x.S)
          dut.io.yInput.poke(y.S)
          dut.io.first.poke(first.B)
          dut.io.enable.poke(enable.B)
          dut.clock.step()
          if (enable) expected = signed((if (first) BigInt(0) else expected) + x * y)
          dut.io.result.expect(expected.S)
        }
        packet(minimum, minimum, first = true, enable = true)
        for (_ <- 0 until 4) packet(minimum, minimum, first = false, enable = true)
        packet(maximum, minimum, first = true, enable = false)
        packet(minimum, maximum, first = false, enable = true)
        packet(maximum, maximum, first = false, enable = true)
        packet(maximum, minimum, first = true, enable = true)
        packet(minimum, minimum, first = false, enable = false)
        // Synchronous reset must override an enabled product and clear history.
        dut.reset.poke(true.B)
        dut.io.xInput.poke(maximum.S)
        dut.io.yInput.poke(maximum.S)
        dut.io.enable.poke(true.B)
        dut.clock.step()
        expected = 0
        dut.io.result.expect(0.S)
        dut.reset.poke(false.B)
        packet(minimum, maximum, first = false, enable = true)
        packet(0, minimum, first = true, enable = true)
      }
    }
  }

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
