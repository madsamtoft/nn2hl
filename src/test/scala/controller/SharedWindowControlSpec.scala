package controller

import chisel3._
import chiseltest._
import control._
import org.scalatest.flatspec.AnyFlatSpec

class SharedWindowControlSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "one configurable WindowControl"

  it should "load different geometries into the same counters and hold configuration during stalls" in {
    val windows = Seq(
      Window(1, 1, 8, 8, 3, 1, 0),
      Window(2, 2, 3, 5, 3, 2, 1),
      Window(1, 3, 2, 4, 1, 1, 0),
      Window(3, 1, 2, 2, 3, 1, 2),
      Window(1, 1, 1, 1, 1, 1, 0))
    test(new WindowControl(WindowLimits(windows), 64)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      def config(p: Window): Unit = {
        dut.io.config.inChannels.poke(p.inChannels.U)
        dut.io.config.outChannels.poke(p.outChannels.U)
        dut.io.config.height.poke(p.height.U)
        dut.io.config.inputWidth.poke(p.width.U)
        dut.io.config.kernelSize.poke(p.kernelSize.U)
        dut.io.config.stride.poke(p.stride.U)
        dut.io.config.padding.poke(p.padding.U)
        dut.io.config.outputHeight.poke(p.outputHeight.U)
        dut.io.config.outputWidth.poke(p.outputWidth.U)
        val inputElements = p.height * p.width
        val outputElements = p.outputHeight * p.outputWidth
        val kernelSpan = (p.kernelSize - 1) * (p.width + 1)
        val channelReset = (p.inChannels - 1) * inputElements
        dut.io.config.inputElements.poke(inputElements.U)
        dut.io.config.inputStorageElements.poke((p.inChannels * inputElements).U)
        dut.io.config.outputElements.poke(outputElements.U)
        dut.io.config.outputChannelStride.poke(math.max(inputElements, outputElements).U)
        dut.io.config.lastInputChannel.poke((p.inChannels - 1).U)
        dut.io.config.lastOutputChannel.poke((p.outChannels - 1).U)
        dut.io.config.lastKernelIndex.poke((p.kernelSize - 1).U)
        dut.io.config.lastOutputY.poke((p.outputHeight - 1).U)
        dut.io.config.lastOutputX.poke((p.outputWidth - 1).U)
        dut.io.config.lastOutputPosition.poke((outputElements - 1).U)
        dut.io.config.initialAddress.poke((-p.padding * (p.width + 1)).S)
        dut.io.config.inputChannelAddressDelta.poke((inputElements - kernelSpan).S)
        dut.io.config.kernelRowAddressDelta.poke((p.width - p.kernelSize + 1).S)
        dut.io.config.outputXAddressDelta.poke((p.stride - kernelSpan - channelReset).S)
        dut.io.config.outputYAddressDelta.poke((p.stride * p.width - (p.outputWidth - 1) *
          p.stride - kernelSpan - channelReset).S)
        dut.io.config.outputChannelAddressDelta.poke((-((p.outputHeight - 1) * p.stride *
          p.width + (p.outputWidth - 1) * p.stride + kernelSpan + channelReset)).S)
        dut.io.config.initialCoordinate.poke((-p.padding).S)
        dut.io.config.kernelResetCoordinateDelta.poke((1 - p.kernelSize).S)
        dut.io.config.outputXCoordinateDelta.poke((p.stride - p.kernelSize + 1).S)
        dut.io.config.outputYCoordinateXDelta.poke((-((p.outputWidth - 1) * p.stride +
          p.kernelSize - 1)).S)
        dut.io.config.outputYCoordinateYDelta.poke((p.stride - p.kernelSize + 1).S)
      }
      dut.io.start.poke(false.B)
      dut.io.outputAdvance.poke(false.B)
      dut.io.advance.poke(false.B)
      config(windows.head)
      dut.clock.step()
      for (p <- windows ++ windows.reverse) {
        config(p)
        dut.io.start.poke(true.B)
        dut.clock.step()
        dut.io.start.poke(false.B)
        // Inputs now describe another layer; the active traversal must not change.
        config(windows.find(_ != p).get)
        var index = 0
        for (oc <- 0 until p.outChannels; oy <- 0 until p.outputHeight;
             ox <- 0 until p.outputWidth; ic <- 0 until p.inChannels;
             ky <- 0 until p.kernelSize; kx <- 0 until p.kernelSize) {
          val y = oy * p.stride + ky - p.padding
          val x = ox * p.stride + kx - p.padding
          val inside = y >= 0 && y < p.height && x >= 0 && x < p.width
          val address = if (inside) ic * p.height * p.width + y * p.width + x else 0
          dut.io.valid.expect(true.B)
          dut.io.padding.expect((!inside).B)
          dut.io.address.expect(address.U)
          dut.io.first.expect((ic == 0 && ky == 0 && kx == 0).B)
          dut.io.endGroup.expect((ic == p.inChannels - 1 &&
            ky == p.kernelSize - 1 && kx == p.kernelSize - 1).B)
          dut.io.last.expect((index == p.outputs * p.taps - 1).B)
          if (index % 23 == 0) {
            dut.io.advance.poke(false.B)
            dut.clock.step(2)
            dut.io.address.expect(address.U)
            dut.io.valid.expect(true.B)
            dut.io.padding.expect((!inside).B)
          }
          dut.io.advance.poke(true.B)
          dut.clock.step()
          index += 1
        }
        dut.io.advance.poke(false.B)
        dut.io.valid.expect(false.B)
        dut.io.last.expect(false.B)
        // Input traversal has ended, but output completion is independent.
        val elements = p.outputHeight * p.outputWidth
        val spacing = math.max(p.height * p.width, elements)
        for (oc <- 0 until p.outChannels; position <- 0 until elements) {
          val expectedAddress = oc * spacing + position
          dut.io.outputValid.expect(true.B)
          dut.io.outputAddress.expect(expectedAddress.U)
          dut.io.outputLast.expect((oc == p.outChannels - 1 && position == elements - 1).B)
          dut.io.outputAdvance.poke(false.B)
          dut.clock.step(2)
          dut.io.outputAddress.expect(expectedAddress.U)
          dut.io.outputAdvance.poke(true.B)
          dut.clock.step()
        }
        dut.io.outputAdvance.poke(false.B)
        dut.io.outputValid.expect(false.B)
        dut.io.outputLast.expect(false.B)
        dut.clock.step()
      }
    }
  }
}
