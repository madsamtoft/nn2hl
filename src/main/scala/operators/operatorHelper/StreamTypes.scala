package operators.operatorHelper

import chisel3._

object StreamTypes {
  class MACBeat(parallelism: Int, xWidth: Int) extends Bundle {
    require(parallelism > 0)
    require(xWidth > 0)
    val x = Vec(parallelism, SInt(xWidth.W))
    val y = Vec(parallelism, SInt(xWidth.W))
    val laneValid = Vec(parallelism, Bool())
    val first = Bool()
    val last = Bool()
  }

  class MACResult(parallelism: Int, accWidth: Int) extends Bundle {
    require(parallelism > 0)
    require(accWidth > 0)
    val data = Vec(parallelism, SInt(accWidth.W))
    val laneValid = Vec(parallelism, Bool())
  }

  class TensorBeat(lanes: Int, dataWidth: Int) extends Bundle {
    require(lanes > 0)
    require(dataWidth > 0)
    val data = Vec(lanes, SInt(dataWidth.W)) // Consecutive tensor elements in row-major order
    val laneValid = Vec(lanes, Bool()) // Marks which lanes contain real elements. Only the final beat may be partial
    val last = Bool() // Marks the final beat of one tensor
  }
}