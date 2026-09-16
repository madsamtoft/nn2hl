import chisel3._
import chisel3.util._
import model.ConvLayerInfo
import operators.{ConvLayerConfig, ConvMAC}
import memory.MEMBlock
import topHelper.DataTypes._

/** One reusable convolution engine, a layer-info ROM, and two alternating banks.
  * Layer 0 reads io.in and writes bank 0. Layer 1 reads bank 0 and writes bank 1.
  * Further layers alternate the banks. Each stored word is a signed INT8
  * activation sign-extended to INT32 after optional ReLU and requantization.
  * Hold the initial image stable until done. Weights/biases come from layers.
  * After outputReady, request final results using readEnable/readAddress;
  * readValid and readData follow one clock later. No reads are accepted on start.
  */
class TopConvMAC(val layers: Seq[ConvLayerInfo]) extends Module {
  ConvLayerInfo.validateProgram(layers)
  private def bits(n: Int): Int = math.max(1, log2Ceil(n))
  private val first = layers.head
  private val last = layers.last
  val outputHeight = last.outputHeight
  val outputWidth = last.outputWidth
  val outputDepth = last.outputElements
  val bankDepth = layers.map(_.outputElements).max

  val io = IO(new Bundle {
    val in = Input(Vec(first.inChannels, Vec(first.pixelY, Vec(first.pixelX, SInt(activationBitWidth.W)))))
    val start = Input(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())
    val outputReady = Output(Bool())
    val currentLayer = Output(UInt(bits(layers.size).W))
    val writeBank = Output(Bool())
    val finalBank = Output(Bool())
    val layerDone = Output(Bool())
    val readEnable = Input(Bool())
    val readAddress = Input(UInt(bits(bankDepth).W))
    val readData = Output(SInt(accumulatorBitWidth.W))
    val readValid = Output(Bool())
  })

  val idle :: launch :: running :: Nil = Enum(3)
  val state = RegInit(idle)
  val layerIndex = RegInit(0.U(bits(layers.size).W))
  val writeBank = RegInit(false.B)
  val finalBank = RegInit(false.B)
  val outputReady = RegInit(false.B)
  val done = RegInit(false.B)
  done := false.B
  io.busy := state =/= idle
  io.done := done
  io.outputReady := outputReady
  io.currentLayer := layerIndex
  io.writeBank := writeBank
  io.finalBank := finalBank

  val conv = Module(new ConvMAC(
    layers.map(_.inChannels).max, layers.map(_.outChannels).max,
    layers.map(_.pixelY).max, layers.map(_.pixelX).max,
    layers.map(_.kernelSize).max, layers.map(_.stride).max, layers.map(_.padding).max
  ))
  val infoTable = VecInit(layers.map { layer =>
    val info = Wire(new ConvLayerConfig)
    info.inChannels := layer.inChannels.U
    info.outChannels := layer.outChannels.U
    info.pixelX := layer.pixelX.U
    info.pixelY := layer.pixelY.U
    info.kernelSize := layer.kernelSize.U
    info.stride := layer.stride.U
    info.padding := layer.padding.U
    info.outputHeight := layer.outputHeight.U
    info.outputWidth := layer.outputWidth.U
    info
  })
  conv.io.info := infoTable(layerIndex)
  conv.io.start := state === launch
  io.layerDone := state === running && conv.io.done

  // Constant parameter tables are generated from the layer-info document.
  private def parameter(values: Vector[BigInt], address: UInt, width: Int): SInt = {
    val table = VecInit(values.map(_.S(width.W)))
    if (values.size == 1) table(0)
    else {
      val safe = Mux(address < values.size.U, address, 0.U)
      table(safe.pad(bits(values.size))(bits(values.size) - 1, 0))
    }
  }
  conv.io.weight := 0.S
  conv.io.bias := 0.S
  for ((layer, index) <- layers.zipWithIndex) {
    when(layerIndex === index.U) {
      conv.io.weight := parameter(layer.weights, conv.io.weightAddress, weightBitWidth)
      conv.io.bias := parameter(layer.bias, conv.io.biasAddress, biasBitWidth)
    }
  }

  // The first image comes from external tensor ports, with the same synchronous
  // response timing as a bank read. No third data bank is needed.
  val image = VecInit((for (c <- 0 until first.inChannels; y <- 0 until first.pixelY; x <- 0 until first.pixelX)
    yield io.in(c)(y)(x)))
  val imageRead = state === running && layerIndex === 0.U && conv.io.inReadEnable
  val imageAddress = Mux(conv.io.inAddress < first.inputElements.U, conv.io.inAddress, 0.U)
  val imageValue = if (first.inputElements == 1) image(0)
    else image(imageAddress.pad(bits(first.inputElements))(bits(first.inputElements) - 1, 0))
  val imageData = RegEnable(imageValue, 0.S(activationBitWidth.W), imageRead)
  val imageValid = RegNext(imageRead, false.B)

  // Requantize the raw sum for the next INT8 layer. Round to nearest, with ties
  // toward +infinity, then saturate. The widened addition preserves the carry.
  val fractionalBits = 30
  val multipliers = layers.map(l => BigInt(math.round(l.requantizationScale * (1L << fractionalBits))))
  val multiplierWidth = multipliers.map(_.bitLength).max + 1
  val multiplier = VecInit(multipliers.map(_.S(multiplierWidth.W)))(layerIndex)
  val useRelu = VecInit(layers.map(_.relu.B))(layerIndex)
  val activated = Mux(useRelu && conv.io.out < 0.S, 0.S(accumulatorBitWidth.W), conv.io.out)
  val product = activated * multiplier
  val rounded = product +& (BigInt(1) << (fractionalBits - 1)).S
  val shifted = rounded >> fractionalBits
  val quantized = Wire(SInt(activationBitWidth.W))
  private val minimum = -(BigInt(1) << (activationBitWidth - 1))
  private val maximum = (BigInt(1) << (activationBitWidth - 1)) - 1
  quantized := Mux(shifted < minimum.S, minimum.S,
    Mux(shifted > maximum.S, maximum.S, shifted))

  val dataBank0 = Module(new MEMBlock(accumulatorBitWidth, bankDepth))
  val dataBank1 = Module(new MEMBlock(accumulatorBitWidth, bankDepth))
  val hostRead = io.readEnable && outputReady && state === idle && !io.start &&
    io.readAddress < outputDepth.U && !reset.asBool
  val layerRead = state === running && layerIndex =/= 0.U && conv.io.inReadEnable

  for ((bank, index) <- Seq(dataBank0, dataBank1).zipWithIndex) {
    val destination = writeBank === (index == 1).B
    val hostSelect = finalBank === (index == 1).B
    bank.io.writeEnable := state === running && conv.io.outValid && destination
    bank.io.writeAddress := conv.io.outAddress
    bank.io.writeData := quantized.pad(accumulatorBitWidth)
    bank.io.readEnable := (layerRead && !destination) || (hostRead && hostSelect)
    bank.io.readAddress := Mux(hostRead, io.readAddress, conv.io.inAddress)
  }

  val bankInput = Mux(writeBank, dataBank0.io.readData, dataBank1.io.readData)
  val bankInputValid = Mux(writeBank, dataBank0.io.readValid, dataBank1.io.readValid)
  conv.io.in := Mux(layerIndex === 0.U, imageData, bankInput.asUInt(activationBitWidth - 1, 0).asSInt)
  conv.io.inValid := Mux(layerIndex === 0.U, imageValid, bankInputValid)

  // Keep internal reads from appearing as host responses.
  io.readValid := RegNext(hostRead, false.B)
  io.readData := Mux(io.readValid, Mux(finalBank, dataBank1.io.readData, dataBank0.io.readData), 0.S)

  switch(state) {
    is(idle) {
      when(io.start) {
        layerIndex := 0.U
        writeBank := false.B
        outputReady := false.B
        state := launch
      }
    }
    is(launch) { state := running }
    is(running) {
      when(conv.io.done) {
        when(layerIndex === (layers.size - 1).U) {
          finalBank := writeBank
          outputReady := true.B
          done := true.B
          state := idle
        }.otherwise {
          layerIndex := layerIndex + 1.U
          writeBank := !writeBank
          state := launch
        }
      }
    }
  }
}
