package interfaces
import chisel3._
import config.HardwareConfig._
class SharedMacPort extends Bundle {
  val x = Output(SInt(activationBitWidth.W))
  val y = Output(SInt(weightBitWidth.W))
  val enable = Output(Bool())
  val first = Output(Bool())
  val result = Input(SInt(accumulatorBitWidth.W))
}
