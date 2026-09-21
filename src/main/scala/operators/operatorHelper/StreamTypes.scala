package operators.operatorHelper

import chisel3._

object StreamTypes {
  class MACBeat(macCount: Int, xWidth: Int) extends Bundle {
    require(macCount > 0)
    require(xWidth > 0)
    require(xWidth > 0)
    val x = Vec(macCount, SInt(xWidth.W))
    val y = Vec(macCount, SInt(xWidth.W))
    val laneValid = Vec(macCount, Bool())
    val first = Bool()
    val last = Bool()
  }

  class MACResult(macCount: Int, accWidth: Int) extends Bundle {
    require(macCount > 0)
    require(accWidth > 0)
    val data = Vec(macCount, SInt(accWidth.W))
    val laneValid = Vec(macCount, Bool())
  }

  class TensorBeat(lanes: Int, dataWidth: Int) extends Bundle {
    require(lanes > 0)
    require(dataWidth > 0)
    val data = Vec(lanes, SInt(dataWidth.W))
    val laneValid = Vec(lanes, Bool())
    val last = Bool()
  }
}