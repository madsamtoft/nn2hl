package operators.operatorHelper

import chisel3._
import topHelper.DataTypes._

class MAC(dataWidth: Int = activationBitWidth, accWidth: Int = accumulatorBitWidth) extends Module {
  require(dataWidth > 0)
  require(accWidth >= 2 * dataWidth, "Accumulator must be wide enough for the product")

  val io = IO(new Bundle {
    val xInput = Input(SInt(dataWidth.W))
    val yInput = Input(SInt(dataWidth.W))
    val enable = Input(Bool())
    val first = Input(Bool())
    val result = Output(SInt(accWidth.W))
  })

  val product = io.xInput * io.yInput
  val accumulator = RegInit(0.S(accWidth.W))

  when(io.enable) {
    when(io.first) {
      accumulator := product.pad(accWidth)
    }.otherwise {
      accumulator := accumulator + product.pad(accWidth)
    }
  }

  io.result := accumulator
}
