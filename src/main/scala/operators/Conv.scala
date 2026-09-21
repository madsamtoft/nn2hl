package operators

import chisel3._
import chisel3.util._

import topHelper.DataTypes._
import operators.operatorHelper.MAC

/** Sequential 2D cross-correlation using one shared MAC.
 *
 * Tensor layout is identical to Conv:
 *   input:   [input channel][row][column]
 *   weights: [output channel][input channel][kernel row][kernel column]
 *   bias:    [output channel]
 *   output:  [output channel][row][column]
 *
 * The complete convolution is calculated sequentially using one MAC.
 *
 * Pulse start for one cycle while idle.
 * Inputs, weights and biases must remain stable while busy is high.
 * done pulses for one cycle when the complete output tensor is available.
 */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int = 1, padding: Int = 0) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)

  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Input(Vec(inChannels, Vec(height, Vec(width, SInt(activationBitWidth.W)))))
    val weights = Input(Vec(outChannels, Vec(inChannels, Vec(kernelSize, Vec(kernelSize, SInt(weightBitWidth.W))))))
    val bias = Input(Vec(outChannels, SInt(biasBitWidth.W)))
    val start = Input(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())

    val out = Output(Vec(outChannels, Vec(outputHeight, Vec(outputWidth, SInt(accumulatorBitWidth.W)))))
  })

  // State
  val idle :: clearMac :: accumulate :: storeOutput :: Nil = Enum(4)
  val state = RegInit(idle)

  // Counters
  val outChannel = RegInit(0.U(counterWidth(outChannels).W))
  val outY = RegInit(0.U(counterWidth(outputHeight).W))
  val outX = RegInit(0.U(counterWidth(outputWidth).W))

  val inChannel = RegInit(0.U(counterWidth(inChannels).W))

  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  // Output storage
  val outputs = RegInit(0.U.asTypeOf(io.out))
  io.out := outputs

  // Control
  val doneReg = RegInit(false.B)

  io.busy := state =/= idle
  io.done := doneReg

  doneReg := false.B

  // Shared MAC
  val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))

  mac.io.clear := state === clearMac
  mac.io.enable := state === accumulate
  mac.io.x_input := 0.S
  mac.io.y_input := io.weights(outChannel)(inChannel)(kernelY)(kernelX)

  // Input coordinate calculation
  val paddedY = (outY * stride.U) +& kernelY
  val paddedX = (outX * stride.U) +& kernelX

  val inside = paddedY >= padding.U && paddedY < (height + padding).U && paddedX >= padding.U && paddedX < (width + padding).U

  val inputY = paddedY - padding.U
  val inputX = paddedX - padding.U

  val safeY = Mux(inside, inputY, 0.U)
  val safeX = Mux(inside, inputX, 0.U)

  when(inside) {
    mac.io.x_input := io.in(inChannel)(safeY)(safeX)
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    // Idle
    is(idle) {
      when(io.start) {
        outChannel := 0.U
        outY := 0.U
        outX := 0.U

        inChannel := 0.U
        kernelY := 0.U
        kernelX := 0.U

        state := clearMac
      }
    }

    // Clear accumulator before a new output element
    is(clearMac) {
      inChannel := 0.U
      kernelY := 0.U
      kernelX := 0.U

      state := accumulate
    }

    // Accumulate
    is(accumulate) {
      when(kernelX === (kernelSize - 1).U) {
        kernelX := 0.U
        when(kernelY === (kernelSize - 1).U) {
          kernelY := 0.U
          when(inChannel === (inChannels - 1).U) {
            inChannel := 0.U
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

    // Store finished output element
    is(storeOutput) {
      outputs(outChannel)(outY)(outX) := mac.io.result + io.bias(outChannel).pad(accumulatorBitWidth)
      // Next output X
      when(outX === (outputWidth - 1).U) {
        outX := 0.U
        // Next output Y
        when(outY === (outputHeight - 1).U) {
          outY := 0.U
          // Next output channel
          when(outChannel === (outChannels - 1).U) {
            outChannel := 0.U
            doneReg := true.B
            state := idle
          }.otherwise {
            outChannel := outChannel + 1.U
            state := clearMac
          }
        }.otherwise {
          outY := outY + 1.U
          state := clearMac
        }
      }.otherwise {
        outX := outX + 1.U
        state := clearMac
      }
    }
  }
}