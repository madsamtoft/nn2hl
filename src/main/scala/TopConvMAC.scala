import chisel3._
import chisel3.util._
import model.ConvLayerInfo
import bundles.ConvLayerConfigBundle
import operators.operatorHelper.MAC

/** Sequential CHW cross-correlation using external memories.
  *
  * Activation memory:
  *   - CHW element addresses.
  *   - One-cycle synchronous read latency.
  *
  * Weight memory:
  *   - OIHW element addresses.
  *   - One-cycle synchronous read latency.
  *
  * Both memories must accept simultaneous reads every clock.
  * Addresses are relative to the active layer's tensors.
  *
  * Processing order:
  *   oc -> oy -> ox -> ic -> ky -> kx
  *
  * The MAC consumes memory responses directly:
  *   - One kernel tap per accumulation cycle.
  *   - One emit cycle per output.
  *   - No full-frame buffer or operand holding registers.
  *
  * Padding contributes zero without issuing memory reads.
  * MAC accumulation and bias addition wrap at 32 bits.
  *
  * MAC clear must be synchronous.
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

  // Coordinates of the output currently being accumulated.
  val oc = RegInit(0.U(32.W))
  val oy = RegInit(0.U(32.W))
  val ox = RegInit(0.U(32.W))

  // Coordinates of the tap whose response is being consumed.
  val ic = RegInit(0.U(32.W))
  val ky = RegInit(0.U(32.W))
  val kx = RegInit(0.U(32.W))

  // Padding status aligned with the current memory response.
  val requestedInside = RegInit(false.B)

  // Terminal-count checks.
  val lastKx = kx === infoReg.kernelSize - 1.U
  val lastKy = ky === infoReg.kernelSize - 1.U
  val lastIc = ic === infoReg.inChannels - 1.U
  val lastTap = lastKx && lastKy && lastIc

  val lastOx = ox === infoReg.outputWidth - 1.U
  val lastOy = oy === infoReg.outputHeight - 1.U
  val lastOc = oc === infoReg.outChannels - 1.U
  val lastOutput = lastOx && lastOy && lastOc

  // Next tap coordinates.
  val nextKx = WireDefault(kx)
  val nextKy = WireDefault(ky)
  val nextIc = WireDefault(ic)

  when(lastKx) {
    nextKx := 0.U

    when(lastKy) {
      nextKy := 0.U

      when(lastIc) {
        nextIc := 0.U
      }.otherwise {
        nextIc := ic + 1.U
      }
    }.otherwise {
      nextKy := ky + 1.U
    }
  }.otherwise {
    nextKx := kx + 1.U
  }

  // Next output coordinates.
  val nextOx = WireDefault(ox)
  val nextOy = WireDefault(oy)
  val nextOc = WireDefault(oc)

  when(lastOx) {
    nextOx := 0.U

    when(lastOy) {
      nextOy := 0.U

      when(lastOc) {
        nextOc := 0.U
      }.otherwise {
        nextOc := oc + 1.U
      }
    }.otherwise {
      nextOy := oy + 1.U
    }
  }.otherwise {
    nextOx := ox + 1.U
  }

  // Coordinates for the memory request being issued this cycle.
  // These can differ from the tap currently being accumulated.
  val issueRead = WireDefault(false.B)

  val readOc = WireDefault(oc)
  val readOy = WireDefault(oy)
  val readOx = WireDefault(ox)

  val readIc = WireDefault(ic)
  val readKy = WireDefault(ky)
  val readKx = WireDefault(kx)

  // Resolve the requested input position.
  val readY =
    (readOy * infoReg.stride +& readKy).zext -
      infoReg.padding.zext

  val readX =
    (readOx * infoReg.stride +& readKx).zext -
      infoReg.padding.zext

  val readInside =
    readY >= 0.S && readY < infoReg.pixelY.zext &&
    readX >= 0.S && readX < infoReg.pixelX.zext

  // CHW activation address.
  val activationAddress =
    (readIc * infoReg.pixelY + readY.asUInt) *
      infoReg.pixelX + readX.asUInt

  // OIHW weight address.
  val weightAddress =
    ((readOc * infoReg.inChannels + readIc) *
      infoReg.kernelSize + readKy) *
      infoReg.kernelSize + readKx

  val readEnabled =
    issueRead && readInside && !reset.asBool

  io.activationAddress :=
    Mux(readInside, activationAddress, 0.U)

  io.activationReadEnable := readEnabled

  io.weightAddress := weightAddress
  io.weightReadEnable := readEnabled

  // MAC consumes the preceding request's memory responses directly.
  val mac = Module(new MAC(dataWidth = 8, accWidth = 32))

  mac.io.x_input := Mux(
    requestedInside,
    io.activation,
    0.S(8.W)
  )

  mac.io.y_input := Mux(
    requestedInside,
    io.weight,
    0.S(8.W)
  )

  mac.io.enable :=
    state === sAccumulate && !reset.asBool

  // Clear on the edge accepting start and on the edge leaving sEmit.
  // The completed sum remains visible throughout sEmit.
  mac.io.clear := state === sIdle || state === sEmit

  // Add the shared layer bias once per output.
  val biasedResult = Wire(SInt(32.W))
  biasedResult := mac.io.result +% infoReg.bias

  // Per-layer requantization and optional ReLU.
  val quantized = layers.map { layer =>
    val requant = Module(
      new operators.Requantize(
        1,
        32,
        8,
        layer.requantizationScale,
        0
      )
    )

    requant.io.in(0) := biasedResult

    if (layer.relu) {
      Mux(
        requant.io.out(0) < 0.S,
        0.S(8.W),
        requant.io.out(0)
      )
    } else {
      requant.io.out(0)
    }
  }

  // Status and result outputs.
  io.selectionValid := validIndex
  io.activeInfo := infoReg
  io.inputCount :=
    infoReg.inChannels * infoReg.pixelY * infoReg.pixelX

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
        oc := 0.U
        oy := 0.U
        ox := 0.U

        ic := 0.U
        ky := 0.U
        kx := 0.U

        // Issue the first tap's request on the start edge.
        readOc := 0.U
        readOy := 0.U
        readOx := 0.U

        readIc := 0.U
        readKy := 0.U
        readKx := 0.U

        issueRead := true.B
        requestedInside := readInside

        state := sAccumulate
      }
    }

    is(sAccumulate) {
      // The MAC accumulates the current response on the exit edge.
      // Tap registers advance on that same edge.
      kx := nextKx
      ky := nextKy
      ic := nextIc

      when(lastTap) {
        // The final product enters the accumulator on this edge.
        // Its completed sum is visible during the following sEmit.
        state := sEmit
      }.otherwise {
        // Request the next tap while consuming the current response.
        readIc := nextIc
        readKy := nextKy
        readKx := nextKx

        issueRead := true.B
        requestedInside := readInside

        // Remain in sAccumulate for the next response.
      }
    }

    is(sEmit) {
      // resultValid is high throughout this cycle.
      // The MAC clears on the ending edge.
      when(lastOutput) {
        oc := 0.U
        oy := 0.U
        ox := 0.U

        finishReg := true.B
        state := sIdle
      }.otherwise {
        oc := nextOc
        oy := nextOy
        ox := nextOx

        ic := 0.U
        ky := 0.U
        kx := 0.U

        // Request the first tap of the next output.
        readOc := nextOc
        readOy := nextOy
        readOx := nextOx

        readIc := 0.U
        readKy := 0.U
        readKx := 0.U

        issueRead := true.B
        requestedInside := readInside

        state := sAccumulate
      }
    }
  }
}