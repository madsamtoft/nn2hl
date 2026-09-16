import chisel3._
import chisel3.util._
import model.ConvLayerInfo
import bundles.ConvLayerConfig
import operators.ConvMAC

/** Minimal example: select an InfoTable entry and load it into ConvMAC. */
class TopConvMAC(val layers: Seq[ConvLayerInfo]) extends Module {
  ConvLayerInfo.validateProgram(layers)
  val io = IO(new Bundle {
    val layerIndex = Input(UInt(math.max(1, log2Ceil(layers.size)).W))
    val load = Input(Bool())
    val selectionValid = Output(Bool())
    val activeInfo = Output(new ConvLayerConfigBundle)
    val loaded = Output(Bool())
    val finish = Output(Bool())
  })

  // The JSON is read during elaboration; these become constant hardware values.
  val infoTable = VecInit(layers.map { layer =>
    val info = Wire(new ConvLayerConfigBundle)
    info.inChannels := layer.inChannels.U
    info.outChannels := layer.outChannels.U
    info.pixelX := layer.pixelX.U
    info.pixelY := layer.pixelY.U
    info.kernelSize := layer.kernelSize.U
    info.stride := layer.stride.U
    info.padding := layer.padding.U
    info.bias := layer.bias.S
    info.outputHeight := layer.outputHeight.U
    info.outputWidth := layer.outputWidth.U
    info
  })

  val conv = Module(new ConvMAC)


  val validIndex = io.layerIndex < layers.size.U
  conv.io.info := 0.U.asTypeOf(new ConvLayerConfig)

  when(validIndex) {
    conv.io.info := infoTable(io.layerIndex)
  }
  conv.io.load := io.load && validIndex

  // Observe the configuration actually stored inside ConvMAC.
  io.activeInfo := conv.io.activeInfo
  io.loaded := conv.io.loaded
  io.selectionValid := validIndex
}
