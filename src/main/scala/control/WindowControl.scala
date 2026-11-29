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
      inChannels = windows.map(_.inChannels).max,
      outChannels = windows.map(_.outChannels).max,
      height = windows.map(_.height).max,
      width = windows.map(_.width).max,
      kernelSize = windows.map(_.kernelSize).max,
      stride = windows.map(_.stride).max,
      padding = windows.map(_.padding).max,
      outputHeight = windows.map(_.outputHeight).max,
      outputWidth = windows.map(_.outputWidth).max
    )
  }
}

/** Stable document geometry, retained for launch-time bounds checks. */
class WindowGeometryConfig(limits: WindowLimits) extends Bundle {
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
  val inputStorageElements = UInt(geometryBits.W)
}

/** Traversal terminal positions derived when a stage configuration is built. */
class WindowTraversalBounds(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  val lastInputChannel = UInt(bits(limits.inChannels).W)
  val lastKernelIndex = UInt(bits(limits.kernelSize).W)
  val lastOutputChannel = UInt(bits(limits.outChannels).W)
  val lastOutputY = UInt(bits(limits.outputHeight).W)
  val lastOutputX = UInt(bits(limits.outputWidth).W)
}

/** Initial state and constant deltas for registered incremental addressing. */
class WindowAddressSteps(limits: WindowLimits) extends Bundle {
  private val geometryBits = WindowConfig.geometryBits(limits)
  val initialAddress = SInt(geometryBits.W)
  val inputChannelAddressDelta = SInt(geometryBits.W)
  val kernelRowAddressDelta = SInt(geometryBits.W)
  val outputXAddressDelta = SInt(geometryBits.W)
  val outputYAddressDelta = SInt(geometryBits.W)
  val outputChannelAddressDelta = SInt(geometryBits.W)
  val initialCoordinate = SInt(geometryBits.W)
  val kernelResetCoordinateDelta = SInt(geometryBits.W)
  // Shared by an output-X step's X update and an output-Y step's Y update.
  val outputCoordinateDelta = SInt(geometryBits.W)
  val outputYCoordinateXDelta = SInt(geometryBits.W)
}

/** Destination-memory layout and completion position for one window stage. */
class WindowOutputConfig(limits: WindowLimits) extends Bundle {
  private val geometryBits = WindowConfig.geometryBits(limits)
  val channelStride = UInt(geometryBits.W)
  val lastPosition = UInt(geometryBits.W)
}

/** Stable per-stage parameters loaded only when the shared controller launches. */
class WindowConfig(limits: WindowLimits) extends Bundle {
  val geometry = new WindowGeometryConfig(limits)
  val traversal = new WindowTraversalBounds(limits)
  val address = new WindowAddressSteps(limits)
  val output = new WindowOutputConfig(limits)
}
object WindowConfig {
  final case class Values(
    inChannels: Int, outChannels: Int, height: Int, inputWidth: Int,
    kernelSize: Int, stride: Int, padding: Int, outputHeight: Int, outputWidth: Int,
    inputStorageElements: Int, lastInputChannel: Int, lastKernelIndex: Int,
    lastOutputChannel: Int, lastOutputY: Int, lastOutputX: Int,
    initialAddress: Int, inputChannelAddressDelta: Int, kernelRowAddressDelta: Int,
    outputXAddressDelta: Int, outputYAddressDelta: Int, outputChannelAddressDelta: Int,
    initialCoordinate: Int, kernelResetCoordinateDelta: Int, outputCoordinateDelta: Int,
    outputYCoordinateXDelta: Int,
    outputChannelStride: Int, lastOutputPosition: Int)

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
  /** Precompute one stage row; no geometry is derived while reads are issued. */
  def values(p: Window, readStride: Int = -1): Values = {
    val inputElements = p.height * p.width
    val actualReadStride = if (readStride < 0) inputElements else readStride
    require(actualReadStride >= inputElements, "Physical channel stride cannot overlap a plane")
    val kernelSpan = (p.kernelSize - 1) * (p.width + 1)
    val channelReset = (p.inChannels - 1) * actualReadStride
    Values(
      inChannels = p.inChannels,
      outChannels = p.outChannels,
      height = p.height,
      inputWidth = p.width,
      kernelSize = p.kernelSize,
      stride = p.stride,
      padding = p.padding,
      outputHeight = p.outputHeight,
      outputWidth = p.outputWidth,
      inputStorageElements = p.inChannels * inputElements,
      lastInputChannel = p.inChannels - 1,
      lastKernelIndex = p.kernelSize - 1,
      lastOutputChannel = p.outChannels - 1,
      lastOutputY = p.outputHeight - 1,
      lastOutputX = p.outputWidth - 1,
      initialAddress = -p.padding * (p.width + 1),
      inputChannelAddressDelta = actualReadStride - kernelSpan,
      kernelRowAddressDelta = p.width - (p.kernelSize - 1),
      outputXAddressDelta = p.stride - kernelSpan - channelReset,
      outputYAddressDelta =
        p.stride * p.width - (p.outputWidth - 1) * p.stride - kernelSpan - channelReset,
      outputChannelAddressDelta =
        -((p.outputHeight - 1) * p.stride * p.width + (p.outputWidth - 1) * p.stride +
          kernelSpan + channelReset),
      initialCoordinate = -p.padding,
      kernelResetCoordinateDelta = -(p.kernelSize - 1),
      outputCoordinateDelta = p.stride - (p.kernelSize - 1),
      outputYCoordinateXDelta = -((p.outputWidth - 1) * p.stride + p.kernelSize - 1),
      outputChannelStride = math.max(inputElements, p.outputHeight * p.outputWidth),
      lastOutputPosition = p.outputHeight * p.outputWidth - 1)
  }

  /** Translate one precomputed stage row into configuration wires or ROM. */
  def assign(config: WindowConfig, p: Window, readStride: Int = -1): Unit = {
    val v = values(p, readStride)
    config.geometry.inChannels := v.inChannels.U
    config.geometry.outChannels := v.outChannels.U
    config.geometry.height := v.height.U
    config.geometry.inputWidth := v.inputWidth.U
    config.geometry.kernelSize := v.kernelSize.U
    config.geometry.stride := v.stride.U
    config.geometry.padding := v.padding.U
    config.geometry.outputHeight := v.outputHeight.U
    config.geometry.outputWidth := v.outputWidth.U
    config.geometry.inputStorageElements := v.inputStorageElements.U
    config.traversal.lastInputChannel := v.lastInputChannel.U
    config.traversal.lastKernelIndex := v.lastKernelIndex.U
    config.traversal.lastOutputChannel := v.lastOutputChannel.U
    config.traversal.lastOutputY := v.lastOutputY.U
    config.traversal.lastOutputX := v.lastOutputX.U
    config.address.initialAddress := v.initialAddress.S
    config.address.inputChannelAddressDelta := v.inputChannelAddressDelta.S
    config.address.kernelRowAddressDelta := v.kernelRowAddressDelta.S
    config.address.outputXAddressDelta := v.outputXAddressDelta.S
    config.address.outputYAddressDelta := v.outputYAddressDelta.S
    config.address.outputChannelAddressDelta := v.outputChannelAddressDelta.S
    config.address.initialCoordinate := v.initialCoordinate.S
    config.address.kernelResetCoordinateDelta := v.kernelResetCoordinateDelta.S
    config.address.outputCoordinateDelta := v.outputCoordinateDelta.S
    config.address.outputYCoordinateXDelta := v.outputYCoordinateXDelta.S
    config.output.channelStride := v.outputChannelStride.U
    config.output.lastPosition := v.lastOutputPosition.U
  }
}

/** Destination-memory position emitted by the shared window controller. */
class WindowOutputPort(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  val advance = Input(Bool())
  val address = Output(UInt(bits(limits.outChannels * math.max(
    limits.height * limits.width, limits.outputHeight * limits.outputWidth) - 1).W))
  val valid = Output(Bool())
  val last = Output(Bool())
}

/** Stage configuration, input traversal, and destination-write progress for one shared controller. */
class WindowControlIO(limits: WindowLimits, capacity: Int, dataWidth: Int) extends Bundle {
  val config = Input(new WindowConfig(limits))
  val traversal = new TraversalIO(1, capacity, dataWidth)
  val output = new WindowOutputPort(limits)
}

/** One physical, runtime-configurable, single-address 2D window controller.
  * start latches a complete configuration and resets read and write counters.
  * Changing config alone has no effect on an active traversal.
  * Order: output channel, output Y, output X, input channel, kernel Y, kernel X.
  */
class WindowControl(limits: WindowLimits, capacity: Int, dataWidth: Int) extends Module {
  require(capacity > 0 && dataWidth > 0)
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  private val geometryBits = WindowConfig.geometryBits(limits)
  private val stateBits = math.max(geometryBits, log2Ceil(BigInt(capacity) + 1) + 1)
  val io = IO(new WindowControlIO(limits, capacity, dataWidth))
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
  io.output.address := writeChannel * config.output.channelStride + writePosition
  io.output.valid := writing
  io.output.last := writing && writeChannel === config.traversal.lastOutputChannel &&
    writePosition === config.output.lastPosition
  when(io.traversal.start) {
    writing := true.B
    writeChannel := 0.U
    writePosition := 0.U
  }.elsewhen(io.output.advance) {
    assert(writing, "Output write after convolution completion")
    when(io.output.last) { writing := false.B }
      .elsewhen(writePosition === config.output.lastPosition) {
        writePosition := 0.U
        writeChannel := writeChannel + 1.U
      }.otherwise { writePosition := writePosition + 1.U }
  }

  private val currentAddress = RegInit(0.S(stateBits.W))
  private val inputX = RegInit(0.S(geometryBits.W))
  private val inputY = RegInit(0.S(geometryBits.W))
  private val inside = inputX >= 0.S && inputX < config.geometry.inputWidth.zext &&
    inputY >= 0.S && inputY < config.geometry.height.zext
  private val firstTap = inputChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  private val lastTap = inputChannel === config.traversal.lastInputChannel &&
    kernelY === config.traversal.lastKernelIndex && kernelX === config.traversal.lastKernelIndex
  private val lastOutput = outputChannel === config.traversal.lastOutputChannel &&
    outputY === config.traversal.lastOutputY && outputX === config.traversal.lastOutputX

  io.traversal.request.address(0) := Mux(busy && inside, currentAddress.asUInt, 0.U)
  io.traversal.request.enable(0) := busy && inside
  io.traversal.request.laneValid(0) := busy
  io.traversal.request.first := busy && firstTap
  io.traversal.request.endGroup := busy && lastTap
  io.traversal.request.last := busy && lastTap && lastOutput
  io.traversal.request.paddingValue := 0.S(dataWidth.W)

  when(io.traversal.start) {
    for ((value, maximum) <- Seq(io.config.geometry.inChannels -> limits.inChannels,
      io.config.geometry.outChannels -> limits.outChannels, io.config.geometry.height -> limits.height,
      io.config.geometry.inputWidth -> limits.width, io.config.geometry.kernelSize -> limits.kernelSize,
      io.config.geometry.stride -> limits.stride, io.config.geometry.outputHeight -> limits.outputHeight,
      io.config.geometry.outputWidth -> limits.outputWidth)) {
      assert(value > 0.U && value <= maximum.U, "Window configuration exceeds hardware bounds")
    }
    assert(io.config.geometry.padding <= limits.padding.U, "Padding exceeds hardware bounds")
    assert(io.config.geometry.inputStorageElements <= capacity.U,
      "Window input exceeds activation memory capacity")
    config := io.config
    busy := true.B
    outputChannel := 0.U
    outputY := 0.U
    outputX := 0.U
    inputChannel := 0.U
    kernelY := 0.U
    kernelX := 0.U
    currentAddress := io.config.address.initialAddress
    inputX := io.config.address.initialCoordinate
    inputY := io.config.address.initialCoordinate
  }.elsewhen(busy && io.traversal.advance) {
    when(kernelX =/= config.traversal.lastKernelIndex) {
      kernelX := kernelX + 1.U
      currentAddress := currentAddress + 1.S
      inputX := inputX + 1.S
    }
      .otherwise {
        kernelX := 0.U
        when(kernelY =/= config.traversal.lastKernelIndex) {
          kernelY := kernelY + 1.U
          currentAddress := currentAddress + config.address.kernelRowAddressDelta
          inputX := inputX + config.address.kernelResetCoordinateDelta
          inputY := inputY + 1.S
        }
          .otherwise {
            kernelY := 0.U
            when(inputChannel =/= config.traversal.lastInputChannel) {
              inputChannel := inputChannel + 1.U
              currentAddress := currentAddress + config.address.inputChannelAddressDelta
              inputX := inputX + config.address.kernelResetCoordinateDelta
              inputY := inputY + config.address.kernelResetCoordinateDelta
            }
              .otherwise {
                inputChannel := 0.U
                when(outputX =/= config.traversal.lastOutputX) {
                  outputX := outputX + 1.U
                  currentAddress := currentAddress + config.address.outputXAddressDelta
                  inputX := inputX + config.address.outputCoordinateDelta
                  inputY := inputY + config.address.kernelResetCoordinateDelta
                }
                  .otherwise {
                    outputX := 0.U
                    when(outputY =/= config.traversal.lastOutputY) {
                      outputY := outputY + 1.U
                      currentAddress := currentAddress + config.address.outputYAddressDelta
                      inputX := inputX + config.address.outputYCoordinateXDelta
                      inputY := inputY + config.address.outputCoordinateDelta
                    }
                      .otherwise {
                        outputY := 0.U
                        when(outputChannel =/= config.traversal.lastOutputChannel) {
                          outputChannel := outputChannel + 1.U
                          currentAddress := currentAddress + config.address.outputChannelAddressDelta
                          inputX := config.address.initialCoordinate
                          inputY := config.address.initialCoordinate
                        }.otherwise { outputChannel := 0.U; busy := false.B }
                      }
                  }
              }
          }
      }
  }
}
