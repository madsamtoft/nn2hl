package control

import chisel3._
import chisel3.util.log2Ceil

/** Hardware bounds, not the active layer's geometry. */
case class WindowLimits(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelHeight: Int, kernelWidth: Int,
                        maxStride: Int, maxPadding: Int, outputHeight: Int, outputWidth: Int) {
  require(Seq(inChannels, outChannels, height, width, kernelHeight, kernelWidth, maxStride, outputHeight, outputWidth).forall(_ > 0) && maxPadding >= 0)
}
object WindowLimits {
  def apply(windows: Seq[Window]): WindowLimits = {
    require(windows.nonEmpty)
    WindowLimits(
      windows.map(_.inChannels).max, windows.map(_.outChannels).max,
      windows.map(_.height).max, windows.map(_.width).max,
      windows.map(_.kernelHeight).max, windows.map(_.kernelWidth).max,
      windows.map(p => p.strideY max p.strideX).max,
      windows.map(p => p.padY max p.padX).max, windows.map(_.outputHeight).max,
      windows.map(_.outputWidth).max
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
  val outputHeight = UInt(bits(limits.outputHeight).W)
  val outputWidth = UInt(bits(limits.outputWidth).W)
  val inputStorageElements = UInt(geometryBits.W)
}

/** Traversal terminal positions derived when a stage configuration is built. */
class WindowTraversalBounds(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  val lastInputChannel = UInt(bits(limits.inChannels).W)
  val lastKernelY = UInt(bits(limits.kernelHeight).W)
  val lastKernelX = UInt(bits(limits.kernelWidth).W)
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
  val initialY = SInt(geometryBits.W)
  val initialX = SInt(geometryBits.W)
  val kernelResetY = SInt(geometryBits.W)
  val kernelResetX = SInt(geometryBits.W)
  val outputXCoordinateDelta = SInt(geometryBits.W)
  val outputYCoordinateXDelta = SInt(geometryBits.W)
  val outputYCoordinateYDelta = SInt(geometryBits.W)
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
    outputHeight: Int, outputWidth: Int,
    inputStorageElements: Int, lastInputChannel: Int, lastKernelY: Int, lastKernelX: Int,
    lastOutputChannel: Int, lastOutputY: Int, lastOutputX: Int,
    initialAddress: Int, inputChannelAddressDelta: Int, kernelRowAddressDelta: Int,
    outputXAddressDelta: Int, outputYAddressDelta: Int, outputChannelAddressDelta: Int,
    initialY: Int, initialX: Int, kernelResetY: Int, kernelResetX: Int, outputXCoordinateDelta: Int,
    outputYCoordinateXDelta: Int, outputYCoordinateYDelta: Int,
    outputChannelStride: Int, lastOutputPosition: Int)

  private def maximum(limits: WindowLimits): BigInt = {
    val plane = BigInt(limits.height) * limits.width
    val output = BigInt(limits.outputHeight) * limits.outputWidth
    BigInt(limits.inChannels) * (plane max output) +
      (BigInt(limits.maxPadding) + (limits.kernelHeight max limits.kernelWidth) + limits.maxStride) *
        (limits.width + limits.outputWidth + 1) + 1
  }
  private[control] def geometryBits(limits: WindowLimits): Int = {
    math.max(2, log2Ceil(maximum(limits) + 1) + 1)
  }
  /** Precompute one stage row; no geometry is derived while reads are issued. */
  def values(p: Window, readStride: Int = -1): Values = {
    val outputElements = p.outputHeight * p.outputWidth
    val inputElements = p.height * p.width
    val actualReadStride = if (readStride < 0) inputElements else readStride
    require(actualReadStride >= inputElements, "Physical channel stride cannot overlap a plane")
    val lastY = p.kernelHeight - 1
    val lastX = p.kernelWidth - 1
    val kernelSpan = lastY * p.width + lastX
    val channelReset = (p.inChannels - 1) * actualReadStride
    val lastColumn = (p.outputWidth - 1) * p.strideX
    val lastRow = (p.outputHeight - 1) * p.strideY
    Values(
      p.inChannels, p.outChannels, p.height, p.width, p.outputHeight, p.outputWidth,
      p.inChannels * inputElements, p.inChannels - 1, lastY, lastX, p.outChannels - 1,
      p.outputHeight - 1, p.outputWidth - 1, -p.padY * p.width - p.padX,
      actualReadStride - kernelSpan, p.width - lastX, p.strideX - kernelSpan - channelReset,
      p.strideY * p.width - lastColumn - kernelSpan - channelReset,
      -(lastRow * p.width + lastColumn + kernelSpan + channelReset),
      -p.padY, -p.padX, -lastY, -lastX, p.strideX - lastX,
      -(lastColumn + lastX), p.strideY - lastY,
      outputElements, outputElements - 1
    )
  }

  /** Translate one precomputed stage row into configuration wires or ROM. */
  def assign(config: WindowConfig, p: Window, readStride: Int = -1): Unit = {
    val v = values(p, readStride)
    config.geometry.inChannels := v.inChannels.U
    config.geometry.outChannels := v.outChannels.U
    config.geometry.height := v.height.U
    config.geometry.inputWidth := v.inputWidth.U
    config.geometry.outputHeight := v.outputHeight.U
    config.geometry.outputWidth := v.outputWidth.U
    config.geometry.inputStorageElements := v.inputStorageElements.U
    config.traversal.lastInputChannel := v.lastInputChannel.U
    config.traversal.lastKernelY := v.lastKernelY.U
    config.traversal.lastKernelX := v.lastKernelX.U
    config.traversal.lastOutputChannel := v.lastOutputChannel.U
    config.traversal.lastOutputY := v.lastOutputY.U
    config.traversal.lastOutputX := v.lastOutputX.U
    config.address.initialAddress := v.initialAddress.S
    config.address.inputChannelAddressDelta := v.inputChannelAddressDelta.S
    config.address.kernelRowAddressDelta := v.kernelRowAddressDelta.S
    config.address.outputXAddressDelta := v.outputXAddressDelta.S
    config.address.outputYAddressDelta := v.outputYAddressDelta.S
    config.address.outputChannelAddressDelta := v.outputChannelAddressDelta.S
    config.address.initialY := v.initialY.S
    config.address.initialX := v.initialX.S
    config.address.kernelResetY := v.kernelResetY.S
    config.address.kernelResetX := v.kernelResetX.S
    config.address.outputXCoordinateDelta := v.outputXCoordinateDelta.S
    config.address.outputYCoordinateXDelta := v.outputYCoordinateXDelta.S
    config.address.outputYCoordinateYDelta := v.outputYCoordinateYDelta.S
    config.output.channelStride := v.outputChannelStride.U
    config.output.lastPosition := v.lastOutputPosition.U
  }
}

/** Destination-memory position emitted by the shared window controller. */
class WindowOutputPort(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  val advance = Input(Bool())
  val address = Output(UInt(bits(limits.outChannels * limits.outputHeight * limits.outputWidth - 1).W))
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
  private val kernelY = RegInit(0.U(bits(limits.kernelHeight).W))
  private val kernelX = RegInit(0.U(bits(limits.kernelWidth).W))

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
    kernelY === config.traversal.lastKernelY && kernelX === config.traversal.lastKernelX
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
      io.config.geometry.inputWidth -> limits.width,
      io.config.geometry.outputHeight -> limits.outputHeight,
      io.config.geometry.outputWidth -> limits.outputWidth)) {
      assert(value > 0.U && value <= maximum.U, "Window configuration exceeds hardware bounds")
    }
    assert(io.config.traversal.lastKernelY < limits.kernelHeight.U &&
      io.config.traversal.lastKernelX < limits.kernelWidth.U, "Kernel exceeds hardware bounds")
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
    inputX := io.config.address.initialX
    inputY := io.config.address.initialY
  }.elsewhen(busy && io.traversal.advance) {
    when(kernelX =/= config.traversal.lastKernelX) {
      kernelX := kernelX + 1.U
      currentAddress := currentAddress + 1.S
      inputX := inputX + 1.S
    }
      .otherwise {
        kernelX := 0.U
        when(kernelY =/= config.traversal.lastKernelY) {
          kernelY := kernelY + 1.U
          currentAddress := currentAddress + config.address.kernelRowAddressDelta
          inputX := inputX + config.address.kernelResetX
          inputY := inputY + 1.S
        }
          .otherwise {
            kernelY := 0.U
            when(inputChannel =/= config.traversal.lastInputChannel) {
              inputChannel := inputChannel + 1.U
              currentAddress := currentAddress + config.address.inputChannelAddressDelta
              inputX := inputX + config.address.kernelResetX
              inputY := inputY + config.address.kernelResetY
            }
              .otherwise {
                inputChannel := 0.U
                when(outputX =/= config.traversal.lastOutputX) {
                  outputX := outputX + 1.U
                  currentAddress := currentAddress + config.address.outputXAddressDelta
                  inputX := inputX + config.address.outputXCoordinateDelta
                  inputY := inputY + config.address.kernelResetY
                }
                  .otherwise {
                    outputX := 0.U
                    when(outputY =/= config.traversal.lastOutputY) {
                      outputY := outputY + 1.U
                      currentAddress := currentAddress + config.address.outputYAddressDelta
                      inputX := inputX + config.address.outputYCoordinateXDelta
                      inputY := inputY + config.address.outputYCoordinateYDelta
                    }
                      .otherwise {
                        outputY := 0.U
                        when(outputChannel =/= config.traversal.lastOutputChannel) {
                          outputChannel := outputChannel + 1.U
                          currentAddress := currentAddress + config.address.outputChannelAddressDelta
                          inputX := config.address.initialX
                          inputY := config.address.initialY
                        }.otherwise { outputChannel := 0.U; busy := false.B }
                      }
                  }
              }
          }
      }
  }
}
