package controller

import chisel3._
import chiseltest._
import control._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.WindowConfigPokes

class SharedWindowControlSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "one configurable WindowControl"

  it should "load different geometries into the same counters and hold configuration during stalls" in {
    val windows = Seq(
      Window(1, 1, 8, 8, 3, 1, 1),
      Window(1, 1, 1, 160, 1, 5, 1, 1, 0, 2),
      Window(1, 1, 1, 80, 1, 3, 1, 1, 0, 1),
      Window(2, 2, 8, 12, 2, 3, 2, 1, 0, 0),
      Window(2, 2, 12, 8, 3, 2, 1, 2, 0, 0),
      Window(2, 2, 3, 5, 3, 2, 1),
      Window(1, 3, 2, 4, 1, 1, 0),
      Window(3, 1, 2, 2, 3, 1, 2),
      Window(1, 1, 1, 1, 1, 1, 0))
    test(new WindowControl(WindowLimits(windows), windows.map(_.elements).max, 8)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.clock.setTimeout(0)
      dut.io.traversal.start.poke(false.B)
      dut.io.output.advance.poke(false.B)
      dut.io.traversal.advance.poke(false.B)
      WindowConfigPokes.poke(dut.io.config, windows.head)
      dut.clock.step()
      for (p <- windows ++ windows.reverse) {
        WindowConfigPokes.poke(dut.io.config, p)
        dut.io.traversal.start.poke(true.B)
        dut.clock.step()
        dut.io.traversal.start.poke(false.B)
        // Inputs now describe another layer; the active traversal must not change.
        WindowConfigPokes.poke(dut.io.config, windows.find(_ != p).get)
        var index = 0
        for (oc <- 0 until p.outChannels; oy <- 0 until p.outputHeight;
             ox <- 0 until p.outputWidth; ic <- 0 until p.inChannels;
             ky <- 0 until p.kernelHeight; kx <- 0 until p.kernelWidth) {
          val y = oy * p.strideY + ky - p.padY
          val x = ox * p.strideX + kx - p.padX
          val inside = y >= 0 && y < p.height && x >= 0 && x < p.width
          val address = if (inside) ic * p.height * p.width + y * p.width + x else 0
          dut.io.traversal.request.laneValid(0).expect(true.B)
          dut.io.traversal.request.enable(0).expect(inside.B)
          dut.io.traversal.request.address(0).expect(address.U)
          dut.io.traversal.request.first.expect((ic == 0 && ky == 0 && kx == 0).B)
          dut.io.traversal.request.endGroup.expect((ic == p.inChannels - 1 &&
            ky == p.kernelHeight - 1 && kx == p.kernelWidth - 1).B)
          dut.io.traversal.request.last.expect((index == p.outputs * p.taps - 1).B)
          if (index % 23 == 0) {
            dut.io.traversal.advance.poke(false.B)
            dut.clock.step(2)
            dut.io.traversal.request.address(0).expect(address.U)
            dut.io.traversal.request.laneValid(0).expect(true.B)
            dut.io.traversal.request.enable(0).expect(inside.B)
          }
          dut.io.traversal.advance.poke(true.B)
          dut.clock.step()
          index += 1
        }
        dut.io.traversal.advance.poke(false.B)
        dut.io.traversal.request.laneValid(0).expect(false.B)
        dut.io.traversal.request.last.expect(false.B)
        // Input traversal has ended, but output completion is independent.
        val elements = p.outputHeight * p.outputWidth
        for (oc <- 0 until p.outChannels; position <- 0 until elements) {
          val expectedAddress = oc * elements + position
          dut.io.output.valid.expect(true.B)
          dut.io.output.address.expect(expectedAddress.U)
          dut.io.output.last.expect((oc == p.outChannels - 1 && position == elements - 1).B)
          dut.io.output.advance.poke(false.B)
          dut.clock.step(2)
          dut.io.output.address.expect(expectedAddress.U)
          dut.io.output.advance.poke(true.B)
          dut.clock.step()
        }
        dut.io.output.advance.poke(false.B)
        dut.io.output.valid.expect(false.B)
        dut.io.output.last.expect(false.B)
        dut.clock.step()
      }
    }
  }
}
