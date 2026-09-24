package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper._

/** Applies ReLU independently to every valid stream lane. */
class ReLu(parallelism: Int, dataWidth: Int) extends Module {
  require(parallelism > 0)
  require(dataWidth > 0)

  val io = IO(new TensorStreamIO(parallelism, dataWidth, dataWidth))
  TensorStream.connectCombinational(io.in, io.out)
  for (lane <- 0 until parallelism) {
    io.out.bits.data(lane) := Mux(
      io.in.bits.data(lane) < 0.S,
      0.S,
      io.in.bits.data(lane)
    )
  }
}