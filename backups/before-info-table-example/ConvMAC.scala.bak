package operators

import chisel3._
import chisel3.util._
import topHelper.DataTypes._
import operatorHelper.MAC

/** Shape of the current layer, supplied by the top-level layer-info ROM. */

import bundles.ConvLayerConfig


/** Shared sequential convolution engine; contains one MAC and no data banks.
  * info is captured on start while idle. Compile-time maxima determine capacity.
  * inReadEnable/inAddress request one input value in CHW order; respond with
  * inValid/in on a later clock edge. Zero padding issues no read request.
  * Supply weight and bias combinationally at weightAddress and biasAddress.
  * Each outValid cycle emits one INT32 sum plus bias at outAddress; the receiver
  * must accept it on that edge. done pulses after the last output is accepted.
  * Products and sums wrap in INT32. Requantization belongs outside this module.
  */
class ConvMAC(
  maxInChannels: Int,
  maxOutChannels: Int,
  maxHeight: Int,
  maxWidth: Int,
  maxKernelSize: Int,
  maxStride: Int = 1,
  maxPadding: Int = 0
) extends Module {
  require(maxInChannels > 0 && maxOutChannels > 0)
  require(maxHeight > 0 && maxWidth > 0 && maxKernelSize > 0)
  require(maxStride > 0 && maxPadding >= 0)
  require(activationBitWidth == weightBitWidth)
  private def capacity(value: BigInt): Int = {
    require(value > 0 && value <= Int.MaxValue, "Convolution capacity must fit an Int")
    value.toInt
  }
  private def bits(size: Int): Int = math.max(1, log2Ceil(size))
  private val maxOutputHeight = capacity(BigInt(maxHeight) + 2 * BigInt(maxPadding))
  private val maxOutputWidth = capacity(BigInt(maxWidth) + 2 * BigInt(maxPadding))
  val inputCapacity = capacity(BigInt(maxInChannels) * maxHeight * maxWidth)
  val outputCapacity = capacity(BigInt(maxOutChannels) * maxOutputHeight * maxOutputWidth)
  val weightCapacity = capacity(BigInt(maxOutChannels) * maxInChannels * maxKernelSize * maxKernelSize)

  val io = IO(new Bundle {
    val info = Input(new ConvLayerConfig)
    val start = Input(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())

    val inReadEnable = Output(Bool())
    val inAddress = Output(UInt(bits(inputCapacity).W))
    val in = Input(SInt(activationBitWidth.W))
    val inValid = Input(Bool())
    val weightAddress = Output(UInt(bits(weightCapacity).W))
    val weight = Input(SInt(weightBitWidth.W))
    val biasAddress = Output(UInt(bits(maxOutChannels).W))
    val bias = Input(SInt(biasBitWidth.W))

    val out = Output(SInt(accumulatorBitWidth.W))
    val outAddress = Output(UInt(bits(outputCapacity).W))
    val outValid = Output(Bool())
  })

  val idle :: clearMac :: requestInput :: waitInput :: accumulate :: storeOutput :: Nil = Enum(6)
  val state = RegInit(idle)
  val info = RegInit(0.U.asTypeOf(new ConvLayerConfig))
  val outX = RegInit(0.U(bits(maxOutputWidth).W))
  val outY = RegInit(0.U(bits(maxOutputHeight).W))
  val outChannel = RegInit(0.U(bits(maxOutChannels).W))
  val inChannel = RegInit(0.U(bits(maxInChannels).W))
  val kernelX = RegInit(0.U(bits(maxKernelSize).W))
  val kernelY = RegInit(0.U(bits(maxKernelSize).W))
  val inputValue = RegInit(0.S(activationBitWidth.W))
  val outputAddress = RegInit(0.U(bits(outputCapacity).W))
  val done = RegInit(false.B)
  done := false.B
  io.done := done
  io.busy := state =/= idle

  val mac = Module(new MAC())
  mac.io.clear := state === clearMac
  mac.io.enable := state === accumulate
  mac.io.x_input := inputValue
  mac.io.y_input := io.weight

  val paddedY = (outY * info.stride) +& kernelY
  val paddedX = (outX * info.stride) +& kernelX
  val inside = paddedY >= info.padding && paddedY < (info.pixelY +& info.padding) &&
    paddedX >= info.padding && paddedX < (info.pixelX +& info.padding)
  val inputY = paddedY - info.padding
  val inputX = paddedX - info.padding
  io.inReadEnable := state === requestInput && inside
  io.inAddress := Mux(inside, (inChannel * info.pixelY +& inputY) * info.pixelX +& inputX, 0.U)
  io.weightAddress := (((outChannel * info.inChannels +& inChannel) * info.kernelSize +& kernelY) * info.kernelSize) +& kernelX
  io.biasAddress := outChannel
  io.out := mac.io.result + io.bias
  io.outAddress := outputAddress
  io.outValid := state === storeOutput

  switch(state) {
    is(idle) {
      when(io.start) {
        assert(io.info.inChannels > 0.U && io.info.inChannels <= maxInChannels.U)
        assert(io.info.outChannels > 0.U && io.info.outChannels <= maxOutChannels.U)
        assert(io.info.pixelX > 0.U && io.info.pixelX <= maxWidth.U)
        assert(io.info.pixelY > 0.U && io.info.pixelY <= maxHeight.U)
        assert(io.info.kernelSize > 0.U && io.info.kernelSize <= maxKernelSize.U)
        assert(io.info.stride > 0.U && io.info.stride <= maxStride.U)
        assert(io.info.padding <= maxPadding.U)
        assert(io.info.outputHeight > 0.U && io.info.outputHeight <= maxOutputHeight.U)
        assert(io.info.outputWidth > 0.U && io.info.outputWidth <= maxOutputWidth.U)
        info := io.info
        // Reset addresses immediately when switching to a smaller layer.
        inChannel := 0.U
        kernelX := 0.U
        kernelY := 0.U
        outX := 0.U
        outY := 0.U
        outChannel := 0.U
        outputAddress := 0.U
        state := clearMac
      }
    }
    is(clearMac) {
      kernelX := 0.U
      kernelY := 0.U
      inChannel := 0.U
      state := requestInput
    }
    is(requestInput) {
      when(inside) {
        state := waitInput
      }.otherwise {
        inputValue := 0.S
        state := accumulate
      }
    }
    is(waitInput) {
      when(io.inValid) {
        inputValue := io.in
        state := accumulate
      }
    }
    is(accumulate) {
      state := requestInput
      when(kernelX === info.kernelSize - 1.U) {
        kernelX := 0.U
        when(kernelY === info.kernelSize - 1.U) {
          kernelY := 0.U
          when(inChannel === info.inChannels - 1.U) {
            state := storeOutput
          }.otherwise {
            inChannel := inChannel + 1.U
          }
        }.otherwise {
          kernelY := kernelY + 1.U
        }
      }.otherwise {
        kernelX := kernelX + 1.U
      }
    }
    is(storeOutput) {
      // outValid lets the parent write this result on the current edge.
      when(outX === info.outputWidth - 1.U && outY === info.outputHeight - 1.U &&
        outChannel === info.outChannels - 1.U) {
        done := true.B
        state := idle
      }.otherwise {
        outputAddress := outputAddress + 1.U
        state := clearMac
        when(outX === info.outputWidth - 1.U) {
          outX := 0.U
          when(outY === info.outputHeight - 1.U) {
            outY := 0.U
            outChannel := outChannel + 1.U
          }.otherwise {
            outY := outY + 1.U
          }
        }.otherwise {
          outX := outX + 1.U
        }
      }
    }
  }
}
