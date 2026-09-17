import chisel3._
import chisel3.util._
import model.ConvLayerInfo
import bundles.ConvLayerConfigBundle
import operators.ConvMAC

/** Select layer configuration, run ConvMAC, and requantize results to signed INT8. */
class TopConvMAC(val layers: Seq[ConvLayerInfo]) extends Module {
  ConvLayerInfo.validateProgram(layers)
  val io = IO(new Bundle {
    val layerIndex = Input(UInt(math.max(1, log2Ceil(layers.size)).W))
    val load = Input(Bool())
    val selectionValid = Output(Bool())
    val activeInfo = Output(new ConvLayerConfigBundle)
    val loaded = Output(Bool())
    val start = Input(Bool())
    val busy = Output(Bool())
    val finish = Output(Bool())
    val weightReadEnable = Output(Bool())
    val weightAddress = Output(UInt(32.W))
    val activationValid = Input(Bool())
    val activation = Input(SInt(8.W))
    // Supply the addressed weight through the operand response cycle.
    val weight = Input(SInt(8.W))
    // Shared layer bias, captured on an accepted configuration load.
    val bias = Input(SInt(32.W))
    val resultValid = Output(Bool())
    val result = Output(SInt(32.W))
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
    info.bias := 0.S // Bias comes from the direct input, not the InfoTable.
    info.outputHeight := layer.outputHeight.U
    info.outputWidth := layer.outputWidth.U
    info
  })

  val conv = Module(new ConvMAC(layers.map(_.inputElements).max))


  val validIndex = io.layerIndex < layers.size.U
  conv.io.info := 0.U.asTypeOf(new ConvLayerConfigBundle)

  when(validIndex) {
    conv.io.info := infoTable(io.layerIndex)
  }
  conv.io.info.bias := io.bias
  conv.io.load := io.load && validIndex && !conv.io.busy
  val activeIndex = RegInit(0.U(math.max(1, log2Ceil(layers.size)).W))
  when(conv.io.load) { activeIndex := io.layerIndex }
  conv.io.start := io.start && !io.load
  conv.io.activationValid := io.activationValid
  conv.io.activation := io.activation
  conv.io.weight := io.weight
  io.busy := conv.io.busy
  io.finish := conv.io.finish
  io.weightReadEnable := conv.io.weightReadEnable
  io.weightAddress := conv.io.weightAddress
  io.resultValid := conv.io.resultValid

  // Match Requantize rounding/saturation; select the configuration that was loaded.
  val quantized = layers.map { layer =>
    val requant = Module(new operators.Requantize(1, 32, 8, layer.requantizationScale, 0))
    requant.io.in(0) := conv.io.result
    if (layer.relu) Mux(requant.io.out(0) < 0.S, 0.S(8.W), requant.io.out(0))
    else requant.io.out(0)
  }
  io.result := VecInit(quantized)(activeIndex)

  // Observe the configuration actually stored inside ConvMAC.
  io.activeInfo := conv.io.activeInfo
  io.loaded := conv.io.loaded
  io.selectionValid := validIndex
}
