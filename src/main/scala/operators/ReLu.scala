package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes._

/** Applies ReLU independently to every valid stream lane. */
class ReLu(parallelism: Int, dataWidth: Int) extends Module {
  require(parallelism > 0)
  require(dataWidth > 0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, dataWidth)))
    val out = Decoupled(new TensorBeat(parallelism, dataWidth))
  })

  io.in.ready := io.out.ready
  io.out.valid := io.in.valid
  io.out.bits.laneValid := io.in.bits.laneValid
  io.out.bits.last := io.in.bits.last

  for (lane <- 0 until parallelism) {
    io.out.bits.data(lane) := Mux(io.in.bits.data(lane) < 0.S, 0.S(dataWidth.W), io.in.bits.data(lane))
  }
}
