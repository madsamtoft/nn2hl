package operators

import chisel3._
import chisel3.util._
import topHelper.DataTypes._
import operatorHelper._

/** Sequential 2D cross-correlation with one shared MAC and one input/output channel.
  * Pulse start while idle; keep image, weights, and bias stable until done.
  * Starts while busy are ignored. done pulses after the final output is stored.
  * Outputs hold their completed values until the next transaction writes them.
  * Each output takes kernelSize * kernelSize + 2 cycles (clear, products, store).
  * INT32 arithmetic wraps on overflow; activation/requantization are separate.
  */
class ConvMAC(height: Int, width: Int, kernelSize: Int, stride: Int = 1, padding: Int = 0
) extends Module {
  require(height > 0 && width > 0)
  require(kernelSize > 0 && stride > 0 && padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)
  require(activationBitWidth == weightBitWidth, "MAC uses equal operand widths")

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  val io = IO(new Bundle {
    val in = Input(Vec(height, Vec(width, SInt(activationBitWidth.W))))
    val weights = Input(Vec(kernelSize, Vec(kernelSize, SInt(weightBitWidth.W))))
    val bias = Input(SInt(biasBitWidth.W))
    val start = Input(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())
    val out = Output(Vec(outputHeight, Vec(outputWidth, SInt(accumulatorBitWidth.W))))
  })

  val idle :: clearMac :: accumulate :: storeOutput :: Nil = Enum(4)
  val state = RegInit(idle)
  val outX = RegInit(0.U(math.max(1, log2Ceil(outputWidth)).W))
  val outY = RegInit(0.U(math.max(1, log2Ceil(outputHeight)).W))
  val kernelX = RegInit(0.U(math.max(1, log2Ceil(kernelSize)).W))
  val kernelY = RegInit(0.U(math.max(1, log2Ceil(kernelSize)).W))
  val outputs = RegInit(0.U.asTypeOf(io.out))
  val done = RegInit(false.B)

  io.out := outputs
  io.busy := state =/= idle
  io.done := done
  done := false.B

  val mac = Module(new MAC())
  mac.io.enable := state === accumulate
  mac.io.first := state === accumulate && kernelX === 0.U && kernelY === 0.U
  mac.io.enable := state === accumulate
  mac.io.yInput := io.weights(kernelY)(kernelX)
  mac.io.xInput := 0.S

  // Work in padded coordinates: check the border before unsigned subtraction.
  // +& preserves the carry so coordinate arithmetic cannot truncate the sum.
  val paddedY = (outY * stride.U) +& kernelY
  val paddedX = (outX * stride.U) +& kernelX
  val inside = paddedY >= padding.U && paddedY < (height + padding).U &&
    paddedX >= padding.U && paddedX < (width + padding).U
  val inputY = paddedY - padding.U
  val inputX = paddedX - padding.U
  // Clamp invalid addresses, including dimensions of size one.
  val safeY = Mux(inside, inputY, 0.U).pad(math.max(1, log2Ceil(height)))
  val safeX = Mux(inside, inputX, 0.U).pad(math.max(1, log2Ceil(width)))
  when(inside) {
    mac.io.xInput := io.in(safeY(math.max(1, log2Ceil(height)) - 1, 0))(
      safeX(math.max(1, log2Ceil(width)) - 1, 0))
  }

  switch(state) {
    is(idle) {
      when(io.start) {
        outX := 0.U
        outY := 0.U
        kernelX := 0.U
        kernelY := 0.U
        state := clearMac
      }
    }
    is(clearMac) {
      kernelX := 0.U
      kernelY := 0.U
      state := accumulate
    }
    is(accumulate) {
      when(kernelX === (kernelSize - 1).U) {
        kernelX := 0.U
        when(kernelY === (kernelSize - 1).U) {
          state := storeOutput
        }.otherwise {
          kernelY := kernelY + 1.U
        }
      }.otherwise {
        kernelX := kernelX + 1.U
      }
    }
    is(storeOutput) {
      // The previous edge accumulated the final product; now capture the sum.
      outputs(outY)(outX) := mac.io.result + io.bias
      when(outX === (outputWidth - 1).U) {
        outX := 0.U
        when(outY === (outputHeight - 1).U) {
          done := true.B
          state := idle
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
