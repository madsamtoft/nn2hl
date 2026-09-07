package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class FlattenTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Flatten"

  it should "flatten in channel, row, column order and respond to input changes" in {
    test(new Flatten(channels = 2, height = 2, width = 3, bitWidth = 8)) { dut =>
      val frames = Seq(
        Seq(
          Seq(Seq(-128, -64, -1), Seq(0, 1, 2)),
          Seq(Seq(3, 4, 5), Seq(63, 126, 127))
        ),
        Seq(
          Seq(Seq(127, 126, 63), Seq(5, 4, 3)),
          Seq(Seq(2, 1, 0), Seq(-1, -64, -128))
        )
      )

      for (frame <- frames) {
        for {
          (channel, c) <- frame.zipWithIndex
          (row, h) <- channel.zipWithIndex
          (value, w) <- row.zipWithIndex
        } dut.io.in(c)(h)(w).poke(value.S)

        // No clock step: flattening is combinational wiring.
        for ((value, index) <- frame.flatten.flatten.zipWithIndex) {
          dut.io.out(index).expect(value.S)
        }
      }
    }
  }

  it should "support a single element and a different bit width" in {
    test(new Flatten(channels = 1, height = 1, width = 1, bitWidth = 4)) { dut =>
      for (value <- Seq(-8, -1, 0, 1, 7)) {
        dut.io.in(0)(0)(0).poke(value.S)
        dut.io.out(0).expect(value.S)
      }
    }
  }
}
