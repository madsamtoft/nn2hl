package operators

import chisel3._
import chiseltest._
import model.ConvLayerInfo
import org.scalatest.flatspec.AnyFlatSpec

class ConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  private def configure(dut: ConvMAC, layer: ConvLayerInfo): Unit = {
    dut.io.start.poke(false.B)
    dut.io.load.poke(false.B)
    dut.io.activationValid.poke(false.B)
    dut.io.weightValid.poke(false.B)
    dut.io.activation.poke(0.S)
    dut.io.weight.poke(0.S)
    dut.io.info_i.inChannels.poke(layer.inChannels.U)
    dut.io.info_i.outChannels.poke(layer.outChannels.U)
    dut.io.info_i.pixelX.poke(layer.pixelX.U)
    dut.io.info_i.pixelY.poke(layer.pixelY.U)
    dut.io.info_i.kernelSize.poke(layer.kernelSize.U)
    dut.io.info_i.stride.poke(layer.stride.U)
    dut.io.info_i.padding.poke(layer.padding.U)
    dut.io.info_i.bias.poke(layer.bias.S)
    dut.io.info_i.outputHeight.poke(layer.outputHeight.U)
    dut.io.info_i.outputWidth.poke(layer.outputWidth.U)
    dut.io.load.poke(true.B)
    dut.clock.step()
    dut.io.load.poke(false.B)
    dut.io.loaded.expect(true.B)
    dut.io.info_o.inChannels.expect(layer.inChannels.U)
    dut.io.info_o.bias.expect(layer.bias.S)
  }

  // This testbench forms windows. ConvMAC consumes pairs, not raw picture order.
  private def runLayer(dut: ConvMAC, layer: ConvLayerInfo, input: Seq[Int], weights: Seq[Int],
      stalls: Boolean = false): Seq[Int] = {
    dut.io.start.poke(true.B)
    dut.clock.step()
    dut.io.start.poke(false.B)
    val results = scala.collection.mutable.ArrayBuffer.empty[Int]
    for (oc <- 0 until layer.outChannels; oy <- 0 until layer.outputHeight; ox <- 0 until layer.outputWidth) {
      var expected = layer.bias
      for (ic <- 0 until layer.inChannels; ky <- 0 until layer.kernelSize; kx <- 0 until layer.kernelSize) {
        val y = oy * layer.stride + ky - layer.padding
        val x = ox * layer.stride + kx - layer.padding
        val activation = if (y < 0 || y >= layer.pixelY || x < 0 || x >= layer.pixelX) 0
          else input((ic * layer.pixelY + y) * layer.pixelX + x)
        val weight = weights(((oc * layer.inChannels + ic) * layer.kernelSize + ky) * layer.kernelSize + kx)
        dut.io.pairReady.expect(true.B)
        dut.io.resultValid.expect(false.B)
        dut.io.finish.expect(false.B)
        dut.io.activation.poke(activation.S)
        dut.io.weight.poke(weight.S)
        if (stalls) {
          // Neither independent valid signal may advance the MAC by itself.
          dut.io.activationValid.poke(true.B)
          dut.io.weightValid.poke(false.B)
          dut.clock.step()
          dut.io.activationValid.poke(false.B)
          dut.io.weightValid.poke(true.B)
          dut.clock.step()
          dut.io.resultValid.expect(false.B)
        }
        dut.io.activationValid.poke(true.B)
        dut.io.weightValid.poke(true.B)
        dut.clock.step()
        expected += activation * weight // Scala Int wraps just like the MAC.
      }
      dut.io.activationValid.poke(false.B)
      dut.io.weightValid.poke(false.B)
      dut.io.resultValid.expect(true.B)
      dut.io.pairReady.expect(false.B)
      dut.io.result.expect(expected.S)
      results += expected
      dut.clock.step()
    }
    dut.io.finish.expect(true.B)
    dut.io.busy.expect(false.B)
    dut.io.resultValid.expect(false.B)
    dut.clock.step()
    dut.io.finish.expect(false.B)
    results.toSeq
  }

  it should "sum a 2x2 input 0,1,2,3 with a 2x2 kernel of ones to 6" in {
    val layer = ConvLayerInfo("small", 1, 1, 2, 2, 2)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      assert(runLayer(dut, layer, 0 until 4, Seq.fill(4)(1)) == Seq(6))
      // Restart without reloading: the MAC must not retain the previous sum.
      assert(runLayer(dut, layer, 0 until 4, Seq.fill(4)(1)) == Seq(6))
    }
  }

  it should "sum two 2x2 input channels 0 through 7 with weights of one to 28" in {
    val layer = ConvLayerInfo("channels", 2, 1, 2, 2, 2)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      assert(runLayer(dut, layer, 0 until 8, Seq.fill(8)(1)) == Seq(28))
    }
  }

  it should "produce all nine overlapping windows of a 4x4 input" in {
    val layer = ConvLayerInfo("larger", 1, 1, 4, 4, 2)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      assert(runLayer(dut, layer, 0 until 16, Seq.fill(4)(1)) ==
        Seq(10, 14, 18, 26, 30, 34, 42, 46, 50))
    }
  }

  it should "handle an 8x8 image with three input channels and two output channels" in {
    val layer = ConvLayerInfo("large_channels", 3, 2, 8, 8, 3, bias = -5)
    val input = (0 until layer.inputElements).map(i => i % 31 - 15)
    val weights = (0 until 54).map(i => i % 7 - 3)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      assert(runLayer(dut, layer, input, weights).size == 72)
    }
  }

  it should "accept padded stride-two windows with gaps in either valid signal" in {
    val layer = ConvLayerInfo("padding", 2, 2, 5, 5, 3, stride = 2, padding = 1, bias = 7)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      runLayer(dut, layer, (0 until 50).map(_ - 25), (0 until 36).map(_ % 5 - 2), stalls = true)
    }
  }

  it should "wrap signed 32-bit bias addition" in {
    val layer = ConvLayerInfo("overflow", 1, 1, 1, 1, 1, bias = Int.MaxValue)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      assert(runLayer(dut, layer, Seq(1), Seq(1)) == Seq(Int.MinValue))
    }
  }

  it should "hold configuration and discard an unfinished sum on reset" in {
    val layer = ConvLayerInfo("reset", 1, 1, 2, 2, 2)
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      configure(dut, layer)
      dut.io.info_i.pixelX.poke(99.U)
      dut.clock.step()
      dut.io.info_o.pixelX.expect(2.U)
      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.start.poke(false.B)
      dut.io.activation.poke(4.S)
      dut.io.weight.poke(3.S)
      dut.io.activationValid.poke(true.B)
      dut.io.weightValid.poke(true.B)
      dut.clock.step()
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)
      dut.io.loaded.expect(false.B)
      dut.io.busy.expect(false.B)
      dut.io.resultValid.expect(false.B)
      dut.io.finish.expect(false.B)
      configure(dut, layer)
      assert(runLayer(dut, layer, 0 until 4, Seq.fill(4)(1)) == Seq(6))
    }
  }
}
