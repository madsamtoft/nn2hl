package operators

import chisel3._
import interfaces.{TensorStreamIO, TensorStreamPort}
import stream.TensorStream

/** Applies ReLU to one stream element. */
class ReLU(dataWidth: Int) extends Module {
  require(dataWidth > 0)

  val io = IO(new TensorStreamIO(1, dataWidth, dataWidth))
  val result = Wire(new TensorStreamPort(1, dataWidth))
  TensorStream.connectCombinational(io.in, result)
  result.bits.data(0) := Mux(io.in.bits.data(0) < 0.S, 0.S, io.in.bits.data(0))
  io.out <> TensorStream.registered(result, 1, dataWidth)
}
