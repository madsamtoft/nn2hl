package operators.operationHelper

import chisel3._
import chiseltest._
import operators.operatorHelper.MAC
import org.scalatest.flatspec.AnyFlatSpec
import testHelper.RandomTestUtils._
import topHelper.DataTypes._

class MACTest extends AnyFlatSpec with ChiselScalatestTester {
  private val dataWidth = activationBitWidth
  private val accWidth = accumulatorBitWidth

  //Test for if MAC module computes the correct result for a given input
  it should "compute MAC operation correctly" in {
    test(new MAC()) { dut =>
      val repetitions = 10
      for (_ <- 0 until repetitions) {
        val x = randomSigned(dataWidth)
        val y = randomSigned(dataWidth)
        dut.io.clear.poke(true.B)
        dut.io.enable.poke(false.B)
        dut.clock.step()
        val expectedProduct = x * y
        val expectedResult = expectedProduct

        dut.io.x_input.poke(x.S)
        dut.io.y_input.poke(y.S)
        dut.io.enable.poke(true.B)
        dut.io.clear.poke(false.B)

        dut.clock.step()

        dut.io.result.expect(expectedResult.S)
      }
    }
  }

  //Test for if MAC module clears the accumulator when clear signal is high
  it should "clear the accumulator when clear signal is high" in {
    test(new MAC(dataWidth, accWidth)) { dut =>
      val x = randomSigned(dataWidth)
      val y = randomSigned(dataWidth)

      dut.io.clear.poke(true.B)
      dut.io.enable.poke(false.B)
      dut.clock.step()

      dut.io.x_input.poke(x.S)
      dut.io.y_input.poke(y.S)
      dut.io.enable.poke(true.B)
      dut.io.clear.poke(false.B)
      dut.clock.step()

      // Now clear the accumulator
      dut.io.clear.poke(true.B)
      dut.clock.step()

      // Check if the result is zero after clearing
      dut.io.result.expect(0.S)
    }
  }

  //test for if MAC module does not update the accumulator when enable signal is low
  it should "not update the accumulator when enable signal is low" in {
    test(new MAC(dataWidth, accWidth)) { dut =>
      val x = randomSigned(dataWidth)
      val y = randomSigned(dataWidth)

      dut.io.clear.poke(true.B)
      dut.io.enable.poke(false.B)
      dut.clock.step()

      dut.io.x_input.poke(x.S)
      dut.io.y_input.poke(y.S)
      dut.io.enable.poke(false.B)
      dut.io.clear.poke(false.B)
      dut.clock.step()

      // Check if the result remains zero when enable is low
      dut.io.result.expect(0.S)
    }
  }

  //test for if MAC module accumulates the result correctly over multiple cycles
  it should "accumulate the result correctly over multiple cycles" in {
    test(new MAC(dataWidth, accWidth)) { dut =>
      val repetitions = 5
      var accumulatedResult = BigInt(0)

      for (_ <- 0 until repetitions) {
        val x = randomSigned(dataWidth)
        val y = randomSigned(dataWidth)

        dut.io.clear.poke(true.B)
        dut.io.enable.poke(false.B)
        dut.clock.step()

        val product = x * y

        dut.io.x_input.poke(x.S)
        dut.io.y_input.poke(y.S)
        dut.io.enable.poke(true.B)
        dut.io.clear.poke(false.B)
        dut.clock.step()

        accumulatedResult += product
        dut.io.result.expect(accumulatedResult.S)
      }
    }
  }
}
