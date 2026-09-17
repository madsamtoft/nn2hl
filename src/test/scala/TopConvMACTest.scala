import chisel3._
import chiseltest._
import model.ConvLayerInfo
import org.scalatest.flatspec.AnyFlatSpec

class TopConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  it should "load each JSON layer into ConvMAC only when requested" in {
    val layers = ConvLayerInfo.load("config/conv_layers.json")
    test(new TopConvMAC(layers)).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      dut.io.bias.poke(0.S)
      dut.io.start.poke(false.B)
      dut.io.activationValid.poke(false.B)
      dut.io.activation.poke(0.S)
      dut.io.weight.poke(0.S)
      dut.io.layerIndex.poke(0.U)
      dut.io.load.poke(false.B)
      dut.io.loaded.expect(false.B)
      for ((layer, index) <- layers.zipWithIndex) {
        dut.io.layerIndex.poke(index.U)
        dut.io.load.poke(false.B)
        dut.io.selectionValid.expect(true.B)
        dut.clock.step()
        dut.io.activeInfo.pixelX.expect((if (index == 0) 0 else layers(index-1).pixelX).U)
        dut.io.bias.poke(layer.bias.S)
        dut.io.load.poke(true.B)
        dut.clock.step()
        dut.io.loaded.expect(true.B)
        dut.io.activeInfo.inChannels.expect(layer.inChannels.U)
        dut.io.activeInfo.outChannels.expect(layer.outChannels.U)
        dut.io.activeInfo.pixelX.expect(layer.pixelX.U)
        dut.io.activeInfo.pixelY.expect(layer.pixelY.U)
        dut.io.activeInfo.kernelSize.expect(layer.kernelSize.U)
        dut.io.activeInfo.stride.expect(layer.stride.U)
        dut.io.activeInfo.padding.expect(layer.padding.U)
        dut.io.activeInfo.bias.expect(layer.bias.S)
        dut.io.activeInfo.outputHeight.expect(layer.outputHeight.U)
        dut.io.activeInfo.outputWidth.expect(layer.outputWidth.U)
      }
    }
  }

  it should "ignore invalid indices without overwriting the stored entry" in {
    val layer = ConvLayerInfo.load("config/conv_layers.json").head
    test(new TopConvMAC(Seq(layer))) { dut =>
      dut.io.bias.poke(0.S)
      dut.io.start.poke(false.B)
      dut.io.activationValid.poke(false.B)
      dut.io.activation.poke(0.S)
      dut.io.weight.poke(0.S)
      dut.io.layerIndex.poke(0.U)
      dut.io.load.poke(true.B)
      dut.clock.step()
      dut.io.activeInfo.pixelX.expect(layer.pixelX.U)
      dut.io.layerIndex.poke(1.U)
      dut.io.selectionValid.expect(false.B)
      dut.clock.step()
      dut.io.activeInfo.pixelX.expect(layer.pixelX.U)
    }
  }
}
