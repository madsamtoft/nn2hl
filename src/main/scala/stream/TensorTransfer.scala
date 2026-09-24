package stream

import chisel3._

class TensorTransfer(parallelism: Int, dataWidth: Int) extends Bundle {
  require(parallelism > 0)
  require(dataWidth > 0)

  val data = Vec(parallelism, SInt(dataWidth.W))
  val laneValid = Vec(parallelism, Bool())
  val last = Bool()
}