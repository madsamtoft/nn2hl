package operators.operatorHelper

import chisel3._
import topHelper.DataTypes._

class MAC(dataWidth: Int = activationBitWidth, accWidth: Int = accumulatorBitWidth) extends Module {
  require(dataWidth > 0)
  require(accWidth >= 2 * dataWidth, "Accumulator must be wide enough for the product")

  val io = IO(new Bundle {
    val x_input = Input(SInt(dataWidth.W))
    val y_input = Input(SInt(dataWidth.W))

    val enable = Input(Bool())
    val clear = Input(Bool())

    val result = Output(SInt(accWidth.W))
  })

  val product = io.x_input * io.y_input
  val accumulator = RegInit(0.S(accWidth.W))

  when(io.clear) {
    accumulator := 0.S
  }.elsewhen(io.enable) {
    accumulator := accumulator + product.pad(accWidth)
  }

  io.result := accumulator
}