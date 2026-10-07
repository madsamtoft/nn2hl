package control

import chisel3._
import chisel3.util.log2Ceil

/** Hardware bounds, not the active layer's geometry. */
case class WindowLimits(inChannels: Int, outChannels: Int, height: Int, width: Int,
                        kernelSize: Int, stride: Int, padding: Int,
                        outputHeight: Int, outputWidth: Int) {
  require(Seq(inChannels, outChannels, height, width, kernelSize, stride,
    outputHeight, outputWidth).forall(_ > 0) && padding >= 0)
}
object WindowLimits {
  def apply(windows: Seq[Window]): WindowLimits = {
    require(windows.nonEmpty)
    WindowLimits(windows.map(_.inChannels).max, windows.map(_.outChannels).max,
      windows.map(_.height).max, windows.map(_.width).max,
      windows.map(_.kernelSize).max, windows.map(_.stride).max,
      windows.map(_.padding).max, windows.map(_.outputHeight).max,
      windows.map(_.outputWidth).max)
  }
}

/** Loaded on start. Output dimensions are calculated by the document loader,
  * avoiding runtime division in the address controller.
  */
class WindowConfig(limits: WindowLimits) extends Bundle {
  private def bits(maximum: Int): Int = math.max(1, log2Ceil(BigInt(maximum) + 1))
  val inChannels = UInt(bits(limits.inChannels).W)
  val outChannels = UInt(bits(limits.outChannels).W)
  val height = UInt(bits(limits.height).W)
  val inputWidth = UInt(bits(limits.width).W)
  val kernelSize = UInt(bits(limits.kernelSize).W)
  val stride = UInt(bits(limits.stride).W)
  val padding = UInt(bits(limits.padding).W)
  val outputHeight = UInt(bits(limits.outputHeight).W)
  val outputWidth = UInt(bits(limits.outputWidth).W)
}
object WindowConfig {
  /** Translate one validated document entry into configuration wires or ROM. */
  def assign(config: WindowConfig, p: Window): Unit = {
    config.inChannels := p.inChannels.U
    config.outChannels := p.outChannels.U
    config.height := p.height.U
    config.inputWidth := p.width.U
    config.kernelSize := p.kernelSize.U
    config.stride := p.stride.U
    config.padding := p.padding.U
    config.outputHeight := p.outputHeight.U
    config.outputWidth := p.outputWidth.U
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
    val address = Output(UInt(math.max(1, log2Ceil(capacity)).W))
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
  private val outputElements = config.outputHeight * config.outputWidth
  private val inputElements = config.height * config.inputWidth
  private val channelStride = Mux(inputElements >= outputElements, inputElements, outputElements)
  io.outputAddress := writeChannel * channelStride + writePosition
  io.outputValid := writing
  io.outputLast := writing && writeChannel === config.outChannels - 1.U &&
    writePosition === outputElements - 1.U
  when(io.start) {
    writing := true.B
    writeChannel := 0.U
    writePosition := 0.U
  }.elsewhen(io.outputAdvance) {
    assert(writing, "Output write after convolution completion")
    when(io.outputLast) { writing := false.B }
      .elsewhen(writePosition === outputElements - 1.U) {
        writePosition := 0.U
        writeChannel := writeChannel + 1.U
      }.otherwise { writePosition := writePosition + 1.U }
  }

  private val inputX = ((outputX * config.stride).zext +& kernelX.zext) -& config.padding.zext
  private val inputY = ((outputY * config.stride).zext +& kernelY.zext) -& config.padding.zext
  private val readStride = io.inputLayout.map(l => Mux(l.spaced, l.channelStride, inputElements)).getOrElse(inputElements)
  private val address = (inputChannel.zext * readStride.zext +&
    inputY * config.inputWidth.zext) +& inputX
  private val inside = inputX >= 0.S && inputX < config.inputWidth.zext &&
    inputY >= 0.S && inputY < config.height.zext
  private val firstTap = inputChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  private val lastTap = inputChannel === config.inChannels - 1.U &&
    kernelY === config.kernelSize - 1.U && kernelX === config.kernelSize - 1.U
  private val lastOutput = outputChannel === config.outChannels - 1.U &&
    outputY === config.outputHeight - 1.U && outputX === config.outputWidth - 1.U

  io.address := Mux(busy && inside, address.asUInt, 0.U)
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
    assert(io.config.inChannels * io.config.height * io.config.inputWidth <= capacity.U,
      "Window input exceeds activation memory capacity")
    config := io.config
    busy := true.B
    outputChannel := 0.U
    outputY := 0.U
    outputX := 0.U
    inputChannel := 0.U
    kernelY := 0.U
    kernelX := 0.U
  }.elsewhen(busy && io.advance) {
    when(kernelX =/= config.kernelSize - 1.U) { kernelX := kernelX + 1.U }
      .otherwise {
        kernelX := 0.U
        when(kernelY =/= config.kernelSize - 1.U) { kernelY := kernelY + 1.U }
          .otherwise {
            kernelY := 0.U
            when(inputChannel =/= config.inChannels - 1.U) { inputChannel := inputChannel + 1.U }
              .otherwise {
                inputChannel := 0.U
                when(outputX =/= config.outputWidth - 1.U) { outputX := outputX + 1.U }
                  .otherwise {
                    outputX := 0.U
                    when(outputY =/= config.outputHeight - 1.U) { outputY := outputY + 1.U }
                      .otherwise {
                        outputY := 0.U
                        when(outputChannel =/= config.outChannels - 1.U) { outputChannel := outputChannel + 1.U }
                          .otherwise { outputChannel := 0.U; busy := false.B }
                      }
                  }
              }
          }
      }
  }
}
