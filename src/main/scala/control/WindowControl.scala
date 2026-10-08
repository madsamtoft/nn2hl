package control

import chisel3._
import chisel3.util.log2Ceil

/** Hardware bounds, not the active layer's geometry. */
case class WindowLimits(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int,
                        stride: Int, padding: Int, outputHeight: Int, outputWidth: Int) {
  require(Seq(inChannels, outChannels, height, width, kernelSize, stride, outputHeight, outputWidth).forall(_ > 0) && padding >= 0)
}
object WindowLimits {
  def apply(windows: Seq[Window]): WindowLimits = {
    require(windows.nonEmpty)
    WindowLimits(
      windows.map(_.inChannels).max, windows.map(_.outChannels).max,
      windows.map(_.height).max, windows.map(_.width).max,
      windows.map(_.kernelSize).max, windows.map(_.stride).max,
      windows.map(_.padding).max, windows.map(_.outputHeight).max,
      windows.map(_.outputWidth).max
    )
  }
}

/** Loaded on start. Output dimensions are calculated by the document loader,
  * avoiding runtime division in the address controller.
  */
class WindowConfig(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  private val geometryBits = WindowConfig.geometryBits(limits)
  val inChannels = UInt(bits(limits.inChannels).W)
  val outChannels = UInt(bits(limits.outChannels).W)
  val height = UInt(bits(limits.height).W)
  val inputWidth = UInt(bits(limits.width).W)
  val kernelSize = UInt(bits(limits.kernelSize).W)
  val stride = UInt(bits(limits.stride).W)
  val padding = UInt(bits(limits.padding).W)
  val outputHeight = UInt(bits(limits.outputHeight).W)
  val outputWidth = UInt(bits(limits.outputWidth).W)

  // These are elaboration-time properties of a Window, carried with the
  // selected row so the shared controller never has to derive them while
  // issuing reads.
  val inputElements = UInt(geometryBits.W)
  val inputStorageElements = UInt(geometryBits.W)
  val outputElements = UInt(geometryBits.W)
  val outputChannelStride = UInt(geometryBits.W)
  val lastInputChannel = UInt(bits(limits.inChannels).W)
  val lastOutputChannel = UInt(bits(limits.outChannels).W)
  val lastKernelIndex = UInt(bits(limits.kernelSize).W)
  val lastOutputY = UInt(bits(limits.outputHeight).W)
  val lastOutputX = UInt(bits(limits.outputWidth).W)
  val lastOutputPosition = UInt(geometryBits.W)
  val initialAddress = SInt(geometryBits.W)
  val inputChannelAddressDelta = SInt(geometryBits.W)
  val kernelRowAddressDelta = SInt(geometryBits.W)
  val outputXAddressDelta = SInt(geometryBits.W)
  val outputYAddressDelta = SInt(geometryBits.W)
  val outputChannelAddressDelta = SInt(geometryBits.W)
  val initialCoordinate = SInt(geometryBits.W)
  val kernelResetCoordinateDelta = SInt(geometryBits.W)
  val outputXCoordinateDelta = SInt(geometryBits.W)
  val outputYCoordinateXDelta = SInt(geometryBits.W)
  val outputYCoordinateYDelta = SInt(geometryBits.W)
}
object WindowConfig {
  private def maximum(limits: WindowLimits): BigInt = {
    val plane = BigInt(limits.height) * limits.width
    val output = BigInt(limits.outputHeight) * limits.outputWidth
    BigInt(limits.inChannels) * (plane max output) +
      BigInt(limits.padding + limits.kernelSize + limits.stride) *
        (limits.width + limits.outputWidth + 1) + 1
  }
  private[control] def geometryBits(limits: WindowLimits): Int = {
    math.max(2, log2Ceil(maximum(limits) + 1) + 1)
  }
  /** Translate one validated document entry into configuration wires or ROM. */
  def assign(config: WindowConfig, p: Window, readStride: Int = -1): Unit = {
    val inputElements = p.height * p.width
    val actualReadStride = if (readStride < 0) inputElements else readStride
    require(actualReadStride >= inputElements, "Physical channel stride cannot overlap a plane")
    val kernelSpan = (p.kernelSize - 1) * (p.width + 1)
    val channelReset = (p.inChannels - 1) * actualReadStride
    config.inChannels := p.inChannels.U
    config.outChannels := p.outChannels.U
    config.height := p.height.U
    config.inputWidth := p.width.U
    config.kernelSize := p.kernelSize.U
    config.stride := p.stride.U
    config.padding := p.padding.U
    config.outputHeight := p.outputHeight.U
    config.outputWidth := p.outputWidth.U
    config.inputElements := inputElements.U
    config.inputStorageElements := (p.inChannels * inputElements).U
    config.outputElements := (p.outputHeight * p.outputWidth).U
    config.outputChannelStride := math.max(inputElements, p.outputHeight * p.outputWidth).U
    config.lastInputChannel := (p.inChannels - 1).U
    config.lastOutputChannel := (p.outChannels - 1).U
    config.lastKernelIndex := (p.kernelSize - 1).U
    config.lastOutputY := (p.outputHeight - 1).U
    config.lastOutputX := (p.outputWidth - 1).U
    config.lastOutputPosition := (p.outputHeight * p.outputWidth - 1).U
    config.initialAddress := (-p.padding * (p.width + 1)).S
    config.inputChannelAddressDelta := (actualReadStride - kernelSpan).S
    config.kernelRowAddressDelta := (p.width - (p.kernelSize - 1)).S
    config.outputXAddressDelta := (p.stride - kernelSpan - channelReset).S
    config.outputYAddressDelta := (p.stride * p.width - (p.outputWidth - 1) * p.stride - kernelSpan - channelReset).S
    config.outputChannelAddressDelta := (-((p.outputHeight - 1) * p.stride * p.width + (p.outputWidth - 1) * p.stride + kernelSpan + channelReset)).S
    config.initialCoordinate := (-p.padding).S
    config.kernelResetCoordinateDelta := (-(p.kernelSize - 1)).S
    config.outputXCoordinateDelta := (p.stride - (p.kernelSize - 1)).S
    config.outputYCoordinateXDelta := (-((p.outputWidth - 1) * p.stride + p.kernelSize - 1)).S
    config.outputYCoordinateYDelta := (p.stride - (p.kernelSize - 1)).S
  }
}
/** One physical, runtime-configurable, single-address 2D window controller.
  * start latches a complete configuration and resets read and write counters.
  * Changing config alone has no effect on an active traversal.
  * Order: output channel, output Y, output X, input channel, kernel Y, kernel X.
  */
class WindowControl(limits: WindowLimits, capacity: Int, physicalLayout: Boolean = false) extends Module {
  require(capacity > 0)
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  private val addressWidth = math.max(1, log2Ceil(capacity))
  private val geometryBits = WindowConfig.geometryBits(limits)
  private val stateBits = math.max(geometryBits, log2Ceil(BigInt(capacity) + 1) + 1)
  val io = IO(new Bundle {
    val config = Input(new WindowConfig(limits))
    val inputLayout = if (physicalLayout) Some(Input(new ReadLayout(capacity))) else None
    val start = Input(Bool())
    val advance = Input(Bool())
    // Advance only when the result has actually been accepted by output memory.
    val outputAdvance = Input(Bool())
    val outputAddress = Output(UInt(bits(limits.outChannels * math.max(
      limits.height * limits.width, limits.outputHeight * limits.outputWidth) - 1).W))
    val outputValid = Output(Bool())
    val outputLast = Output(Bool())
    val address = Output(UInt(addressWidth.W))
    val valid = Output(Bool())
    val padding = Output(Bool())
    val first = Output(Bool())
    val endGroup = Output(Bool())
    val last = Output(Bool())
  })
  private val config = RegInit(0.U.asTypeOf(new WindowConfig(limits)))
  private val busy = RegInit(false.B)
  private val outputChannel = RegInit(0.U(bits(limits.outChannels).W))
  private val outputY = RegInit(0.U(bits(limits.outputHeight).W))
  private val outputX = RegInit(0.U(bits(limits.outputWidth).W))
  private val inputChannel = RegInit(0.U(bits(limits.inChannels).W))
  private val kernelY = RegInit(0.U(bits(limits.kernelSize).W))
  private val kernelX = RegInit(0.U(bits(limits.kernelSize).W))

  private val writeChannel = RegInit(0.U(bits(limits.outChannels).W))
  private val writePosition = RegInit(0.U(bits(limits.outputHeight * limits.outputWidth).W))
  private val writing = RegInit(false.B)
  io.outputAddress := writeChannel * config.outputChannelStride + writePosition
  io.outputValid := writing
  io.outputLast := writing && writeChannel === config.lastOutputChannel &&
    writePosition === config.lastOutputPosition
  when(io.start) {
    writing := true.B
    writeChannel := 0.U
    writePosition := 0.U
  }.elsewhen(io.outputAdvance) {
    assert(writing, "Output write after convolution completion")
    when(io.outputLast) { writing := false.B }
      .elsewhen(writePosition === config.lastOutputPosition) {
        writePosition := 0.U
        writeChannel := writeChannel + 1.U
      }.otherwise { writePosition := writePosition + 1.U }
  }

  private val currentAddress = RegInit(0.S(stateBits.W))
  private val inputX = RegInit(0.S(geometryBits.W))
  private val inputY = RegInit(0.S(geometryBits.W))
  private val inside = inputX >= 0.S && inputX < config.inputWidth.zext &&
    inputY >= 0.S && inputY < config.height.zext
  private val firstTap = inputChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  private val lastTap = inputChannel === config.lastInputChannel &&
    kernelY === config.lastKernelIndex && kernelX === config.lastKernelIndex
  private val lastOutput = outputChannel === config.lastOutputChannel &&
    outputY === config.lastOutputY && outputX === config.lastOutputX

  io.address := Mux(busy && inside, currentAddress.asUInt, 0.U)
  io.valid := busy
  io.padding := busy && !inside
  io.first := busy && firstTap
  io.endGroup := busy && lastTap
  io.last := busy && lastTap && lastOutput

  when(io.start) {
    for ((value, maximum) <- Seq(io.config.inChannels -> limits.inChannels,
      io.config.outChannels -> limits.outChannels, io.config.height -> limits.height,
      io.config.inputWidth -> limits.width, io.config.kernelSize -> limits.kernelSize,
      io.config.stride -> limits.stride, io.config.outputHeight -> limits.outputHeight,
      io.config.outputWidth -> limits.outputWidth)) {
      assert(value > 0.U && value <= maximum.U, "Window configuration exceeds hardware bounds")
    }
    assert(io.config.padding <= limits.padding.U, "Padding exceeds hardware bounds")
    assert(io.config.inputStorageElements <= capacity.U,
      "Window input exceeds activation memory capacity")
    config := io.config
    busy := true.B
    outputChannel := 0.U
    outputY := 0.U
    outputX := 0.U
    inputChannel := 0.U
    kernelY := 0.U
    kernelX := 0.U
    currentAddress := io.config.initialAddress
    inputX := io.config.initialCoordinate
    inputY := io.config.initialCoordinate
  }.elsewhen(busy && io.advance) {
    when(kernelX =/= config.lastKernelIndex) {
      kernelX := kernelX + 1.U
      currentAddress := currentAddress + 1.S
      inputX := inputX + 1.S
    }
      .otherwise {
        kernelX := 0.U
        when(kernelY =/= config.lastKernelIndex) {
          kernelY := kernelY + 1.U
          currentAddress := currentAddress + config.kernelRowAddressDelta
          inputX := inputX + config.kernelResetCoordinateDelta
          inputY := inputY + 1.S
        }
          .otherwise {
            kernelY := 0.U
            when(inputChannel =/= config.lastInputChannel) {
              inputChannel := inputChannel + 1.U
              currentAddress := currentAddress + config.inputChannelAddressDelta
              inputX := inputX + config.kernelResetCoordinateDelta
              inputY := inputY + config.kernelResetCoordinateDelta
            }
              .otherwise {
                inputChannel := 0.U
                when(outputX =/= config.lastOutputX) {
                  outputX := outputX + 1.U
                  currentAddress := currentAddress + config.outputXAddressDelta
                  inputX := inputX + config.outputXCoordinateDelta
                  inputY := inputY + config.kernelResetCoordinateDelta
                }
                  .otherwise {
                    outputX := 0.U
                    when(outputY =/= config.lastOutputY) {
                      outputY := outputY + 1.U
                      currentAddress := currentAddress + config.outputYAddressDelta
                      inputX := inputX + config.outputYCoordinateXDelta
                      inputY := inputY + config.outputYCoordinateYDelta
                    }
                      .otherwise {
                        outputY := 0.U
                        when(outputChannel =/= config.lastOutputChannel) {
                          outputChannel := outputChannel + 1.U
                          currentAddress := currentAddress + config.outputChannelAddressDelta
                          inputX := config.initialCoordinate
                          inputY := config.initialCoordinate
                        }.otherwise { outputChannel := 0.U; busy := false.B }
                      }
                  }
              }
          }
      }
  }
}
