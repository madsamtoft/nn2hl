package controller

import chisel3._
import chiseltest._
import control.{PoolControl, PoolWindow}
import org.scalatest.flatspec.AnyFlatSpec

class PoolAddressSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "pooling address traversal"

  private val cases = Seq(
    ("1x160 input with 1x5 kernel", PoolWindow(Seq(2, 1, 160), Seq(1, 5), Seq(1, 2), Seq(0, 2, 0, 2), 8), 160),
    ("1x80 input with 1x3 kernel", PoolWindow(Seq(2, 1, 80), Seq(1, 3), Seq(1, 2), Seq(0, 1, 0, 1), 8), 80),
    ("8x12 input with 2x3 kernel", PoolWindow(Seq(2, 8, 12), Seq(2, 3), Seq(1, 2), Seq(0, 0, 0, 0), 8), 96),
    ("12x8 input with 3x2 kernel", PoolWindow(Seq(2, 12, 8), Seq(3, 2), Seq(2, 1), Seq(0, 0, 0, 0), 8), 96),
    ("8x8 input with 3x3 kernel", PoolWindow(Seq(2, 8, 8), Seq(3, 3), Seq(1, 1), Seq(1, 1, 1, 1), 8), 64),
    ("overlapping rectangular windows and spaced channels", PoolWindow(Seq(3, 4, 5), Seq(3, 2), Seq(1, 1), Seq(1, 2, 0, 1), 8), 32),
    ("strides larger than the kernel", PoolWindow(Seq(2, 5, 7), Seq(2, 3), Seq(3, 4), Seq(0, 0, 1, 2), 8), 35),
    ("singleton dimensions and a stride equal to capacity", PoolWindow(Seq(1, 1, 1), Seq(1, 1), Seq(1, 1), Seq(0, 0, 0, 0), 8), 1),
    ("fully padded windows and negative intermediate addresses", PoolWindow(Seq(2, 2, 3), Seq(1, 2), Seq(2, 1), Seq(3, 4, 2, 3), 8), 9),
    ("MNIST pool1 geometry", PoolWindow(Seq(32, 28, 28), Seq(2, 2), Seq(2, 2), Seq(0, 0, 0, 0), 8), 784),
    ("MNIST pool2 geometry", PoolWindow(Seq(64, 14, 14), Seq(2, 2), Seq(2, 2), Seq(0, 0, 0, 0), 8), 196)
  )

  for ((name, p, stride) <- cases) {
    it should s"preserve every request, stall and restart for $name" in {
      val capacity = math.max(p.elements, p.channels * stride)
      test(new PoolControl(p, capacity, 8, Some(stride)))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(0)
          // Independent coordinate oracle; include disabled padding packets and metadata.
          val taps = for {
            c <- 0 until p.channels
            oy <- 0 until p.outputHeight
            ox <- 0 until p.outputWidth
            ky <- 0 until p.kernel(0)
            kx <- 0 until p.kernel(1)
          } yield {
            val y = oy * p.strides(0) + ky - p.pads(0)
            val x = ox * p.strides(1) + kx - p.pads(1)
            val inside = y >= 0 && y < p.shape(1) && x >= 0 && x < p.shape(2)
            (if (inside) c * stride + y * p.shape(2) + x else 0,
              inside, ky == 0 && kx == 0,
              ky == p.kernel(0) - 1 && kx == p.kernel(1) - 1)
          }
          def idle(): Unit = {
            dut.io.request.address(0).expect(0.U)
            dut.io.request.enable(0).expect(false.B)
            dut.io.request.laneValid(0).expect(false.B)
            dut.io.request.first.expect(false.B)
            dut.io.request.endGroup.expect(false.B)
            dut.io.request.last.expect(false.B)
          }
          def check(i: Int): Unit = {
            val (address, enabled, first, end) = taps(i)
            dut.io.request.address(0).expect(address.U)
            dut.io.request.enable(0).expect(enabled.B)
            dut.io.request.laneValid(0).expect(true.B)
            dut.io.request.first.expect(first.B)
            dut.io.request.endGroup.expect(end.B)
            dut.io.request.last.expect((i == taps.size - 1).B)
            dut.io.request.paddingValue.expect((-128).S)
          }
          def start(): Unit = {
            // start takes precedence over advance, even in a live window.
            dut.io.start.poke(true.B)
            dut.io.advance.poke(true.B)
            dut.clock.step()
            dut.io.start.poke(false.B)
            dut.io.advance.poke(false.B)
            check(0)
          }
          dut.io.start.poke(false.B)
          dut.io.advance.poke(true.B)
          dut.clock.step(2)
          idle()
          start()
          for (i <- 0 until math.min(7, taps.size)) {
            check(i)
            dut.io.advance.poke(true.B)
            dut.clock.step()
          }
          start()
          dut.reset.poke(true.B)
          dut.clock.step()
          dut.reset.poke(false.B)
          idle()
          for (run <- 0 until 2) {
            start()
            for (i <- taps.indices) {
              check(i)
              if ((i + run) % 11 == 0 || i == taps.size - 1) {
                dut.io.advance.poke(false.B)
                dut.clock.step(2)
                check(i)
              }
              dut.io.advance.poke(true.B)
              dut.clock.step()
            }
            idle()
            dut.clock.step(2)
            idle()
          }
        }
    }
  }
}
