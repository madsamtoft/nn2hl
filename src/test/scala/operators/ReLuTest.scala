package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ReLuTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "ReLu"

  it should "clamp negative values and preserve zero and positive values independently" in {
    test(new ReLu(features = 6, bitWidth = 8)) { dut =>
      val frames = Seq(
        Seq(-128, -42, -1, 0, 1, 127),
        Seq(127, 1, 0, -1, -42, -128)
      )
      for (frame <- frames) {
        for ((value, i) <- frame.zipWithIndex) dut.io.in(i).poke(value.S)
        // No clock step: outputs must respond combinationally.
        for ((value, i) <- frame.zipWithIndex) {
          dut.io.out(i).expect(math.max(0, value).S)
        }
      }
    }
  }

  for (bits <- Seq(1, 4)) {
    it should s"handle every signed $bits-bit value for a single element" in {
      test(new ReLu(features = 1, bitWidth = bits)) { dut =>
        val limit = 1 << (bits - 1)
        for (value <- -limit until limit) {
          dut.io.in(0).poke(value.S)
          dut.io.out(0).expect(math.max(0, value).S)
        }
      }
    }
  }
}
