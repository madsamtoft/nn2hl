import chisel3._
import chisel3.util._
import model.ConvLayerInfo
import bundles._
import operators.operatorHelper.MAC

/** Sequential CHW cross-correlation using external memories.
  *
  * Memory requirements:
  *   - Activation memory uses CHW element addresses.
  *   - Weight memory uses OIHW element addresses.
  *   - Both memories have one-cycle synchronous read latency.
  *   - Both memories accept simultaneous reads every clock.
  *   - Addresses are relative to the active layer's tensors.
  *
  * Processing order:
  *   output channel -> output y -> output x ->
  *   input channel -> kernel y -> kernel x
  *
  * The MAC consumes memory responses directly:
  *   - One kernel tap per accumulation cycle.
  *   - One emit cycle per output.
  *   - No full-frame buffer or operand holding registers.
  *
  * Padding contributes zero without issuing memory reads.
  * Accumulation and bias addition wrap at 32 bits.
  *
  * MAC must support one accumulation per clock and synchronous first-product load.
  * Requantize must be combinational.
  *
  * Results have no backpressure and are valid for one cycle.
  * Load and start are accepted only while idle.
  * Load has priority over start.
  */
class TopConvMAC(val layers: Seq[ConvLayerInfo]) extends Module {
  ConvLayerInfo.validateProgram(layers)

  private val layerIndexW = math.max(1, log2Ceil(layers.size))

  val io = IO(new Bundle {
    // Configuration.
    val layerIndex = Input(UInt(layerIndexW.W))
    val load = Input(Bool())
    val selectionValid = Output(Bool())
    val activeInfo = Output(new ConvLayerConfigBundle)

    val inputCount = Output(UInt(32.W))
    val loaded = Output(Bool())

    // Execution control.
    val start = Input(Bool())
    val busy = Output(Bool())
    val finish = Output(Bool())

    // External activation memory.
    val activationReadEnable = Output(Bool())
    val activationAddress = Output(UInt(32.W))
    val activation = Input(SInt(8.W))

    // External weight memory.
    val weightReadEnable = Output(Bool())
    val weightAddress = Output(UInt(32.W))
    val weight = Input(SInt(8.W))

    // Shared layer bias, captured on load.
    val bias = Input(SInt(32.W))

    // Result interface.
    val resultValid = Output(Bool())
    val result = Output(SInt(32.W))
  })

  // Static layer configuration table.
  val infoTable = VecInit(layers.map { layer =>
    val config = Wire(new ConvLayerConfigBundle)

    config.inChannels := layer.inChannels.U
    config.outChannels := layer.outChannels.U
    config.pixelX := layer.pixelX.U
    config.pixelY := layer.pixelY.U
    config.kernelSize := layer.kernelSize.U
    config.stride := layer.stride.U
    config.padding := layer.padding.U
    config.bias := 0.S
    config.outputHeight := layer.outputHeight.U
    config.outputWidth := layer.outputWidth.U

    config
  })

  val sIdle :: sAccumulate :: sEmit :: Nil = Enum(3)
  val state = RegInit(sIdle)

  // Active configuration.
  val infoReg = RegInit(0.U.asTypeOf(new ConvLayerConfigBundle))
  val activeIndex = RegInit(0.U(layerIndexW.W))
  val loadedReg = RegInit(false.B)
  val finishReg = RegInit(false.B)

  val validIndex = io.layerIndex < layers.size.U

  val startAccepted =
    state === sIdle &&
    io.start &&
    !io.load &&
    loadedReg &&
    !reset.asBool

  // Shared zero value for coordinate assignments.
  val resetCrd = 0.U.asTypeOf(new Coordinates3D)

  // Current output: output channel, output row, output column.
  val outputCrd = RegInit(0.U.asTypeOf(new Coordinates3D))

  // Current tap: input channel, kernel row, kernel column.
  // During sAccumulate, this identifies the response being consumed.
  val tapCrd = RegInit(0.U.asTypeOf(new Coordinates3D))

  // Padding status aligned with the current memory response.
  val requestedInside = RegInit(false.B)

  // Terminal-count checks for the current tap.
  val lastTapX = tapCrd.x === infoReg.kernelSize - 1.U
  val lastTapY = tapCrd.y === infoReg.kernelSize - 1.U
  val lastTapChannel = tapCrd.channel === infoReg.inChannels - 1.U
  val lastTap = lastTapX && lastTapY && lastTapChannel

  // Terminal-count checks for the current output.
  val lastOutputX = outputCrd.x === infoReg.outputWidth - 1.U
  val lastOutputY = outputCrd.y === infoReg.outputHeight - 1.U
  val lastOutputChannel = outputCrd.channel === infoReg.outChannels - 1.U
  val lastOutput = lastOutputX && lastOutputY && lastOutputChannel

  // Combinational next-tap coordinates.
  // Fields retain their current values unless overridden.
  val nextTap = WireDefault(tapCrd)

  when(lastTapX) {
    nextTap.x := 0.U
    when(lastTapY) {
      nextTap.y := 0.U
      when(lastTapChannel) {
        nextTap.channel := 0.U
      }.otherwise {
        nextTap.channel := tapCrd.channel + 1.U
      }
    }.otherwise {
      nextTap.y := tapCrd.y + 1.U
    }
  }.otherwise {
    nextTap.x := tapCrd.x + 1.U
  }

  // Combinational next-output coordinates.
  val nextOutput = WireDefault(outputCrd)

  when(lastOutputX) {
    nextOutput.x := 0.U
    when(lastOutputY) {
      nextOutput.y := 0.U
      when(lastOutputChannel) {
        nextOutput.channel := 0.U
      }.otherwise {
        nextOutput.channel := outputCrd.channel + 1.U
      }
    }.otherwise {
      nextOutput.y := outputCrd.y + 1.U
    }
  }.otherwise {
    nextOutput.x := outputCrd.x + 1.U
  }

  // Coordinates for the request being issued this cycle.
  // The state machine overrides these to select the next tap.
  val issueRead = WireDefault(false.B)
  val readOutput = WireDefault(outputCrd)
  val readTap = WireDefault(tapCrd)

  // Resolve the requested input position, including padding.
  val readY = (readOutput.y * infoReg.stride +& readTap.y).zext -infoReg.padding.zext
  val readX = (readOutput.x * infoReg.stride +& readTap.x).zext -infoReg.padding.zext
  val readInside = readY >= 0.S && readY < infoReg.pixelY.zext && readX >= 0.S && readX < infoReg.pixelX.zext

  // CHW activation address.
  val activationAddress =
    (readTap.channel * infoReg.pixelY + readY.asUInt) *
      infoReg.pixelX + readX.asUInt

  // OIHW weight address.
  val weightAddress =
    ((readOutput.channel * infoReg.inChannels + readTap.channel) *
      infoReg.kernelSize + readTap.y) *
      infoReg.kernelSize + readTap.x

  val readEnabled = issueRead && readInside && !reset.asBool

  io.activationAddress := Mux(readInside, activationAddress, 0.U)
  io.activationReadEnable := readEnabled

  io.weightAddress := weightAddress
  io.weightReadEnable := readEnabled

  // Consume the preceding request's memory responses directly.
  val mac = Module(new MAC(dataWidth = 8, accWidth = 32))

  val macActive = state === sAccumulate && !reset.asBool
  mac.io.xInput := Mux(macActive && requestedInside, io.activation, 0.S(8.W))
  mac.io.yInput := Mux(macActive && requestedInside, io.weight, 0.S(8.W))
  mac.io.enable := macActive

  // The current MAC's first signal loads its product independently of enable.
  // With zero operands outside sAccumulate, this implements synchronous clear
  // on idle/emit edges and preserves the completed sum throughout sEmit.
  mac.io.first := state === sIdle || state === sEmit

  // Add the shared bias once per output, with 32-bit wrapping.
  val biasedResult = Wire(SInt(32.W))
  biasedResult := mac.io.result +% infoReg.bias

  // Per-layer requantization and optional ReLU.
  val quantized = layers.map { layer =>
    val requant = Module(
      new operators.Requantize(
        shape = Seq(1),
        inputWidth = 32,
        outputWidth = 8,
        scale = layer.requantizationScale,
        outputZeroPoint = 0
      )
    )

    // Seq(1) is a one-dimensional tensor with one signed element.
    val requantIn = requant.io.in.asInstanceOf[Vec[SInt]]
    val requantOut = requant.io.out.asInstanceOf[Vec[SInt]]
    requantIn(0) := biasedResult

    if (layer.relu) {
      Mux(
        requantOut(0) < 0.S,
        0.S(8.W),
        requantOut(0)
      )
    } else {
      requantOut(0)
    }
  }

  // Status and result outputs.
  io.selectionValid := validIndex
  io.activeInfo := infoReg

  io.inputCount := infoReg.inChannels * infoReg.pixelY * infoReg.pixelX

  io.loaded := loadedReg
  io.busy := state =/= sIdle
  io.finish := finishReg

  io.resultValid := state === sEmit
  io.result := VecInit(quantized)(activeIndex)

  // Completion is a one-cycle pulse.
  finishReg := false.B

  switch(state) {
    is(sIdle) {
      // Load has priority, including an invalid load request.
      when(io.load) {
        when(validIndex) {
          infoReg := infoTable(io.layerIndex)
          infoReg.bias := io.bias
          activeIndex := io.layerIndex
          loadedReg := true.B
        }
      }.elsewhen(startAccepted) {
        // Initialize the current output and tap.
        outputCrd := resetCrd
        tapCrd := resetCrd

        // Request the first tap on the edge accepting start.
        readOutput := resetCrd
        readTap := resetCrd

        issueRead := true.B
        requestedInside := readInside

        state := sAccumulate
      }
    }

    is(sAccumulate) {
      // MAC consumes the current response on this edge.
      // Advance coordinates on the same edge.
      tapCrd := nextTap

      when(lastTap) {
        // The completed sum becomes visible during sEmit.
        state := sEmit
      }.otherwise {
        // Request the next tap while consuming the current response.
        readTap := nextTap

        issueRead := true.B
        requestedInside := readInside

        // Remain in sAccumulate.
      }
    }

    is(sEmit) {
      // resultValid is high throughout this cycle.
      // MAC clears on the ending edge.
      when(lastOutput) {
        outputCrd := resetCrd

        finishReg := true.B
        state := sIdle
      }.otherwise {
        // Advance to the next output and reset its tap position.
        outputCrd := nextOutput
        tapCrd := resetCrd

        // Request the first tap of the next output.
        readOutput := nextOutput
        readTap := resetCrd

        issueRead := true.B
        requestedInside := readInside

        state := sAccumulate
      }
    }
  }
}
