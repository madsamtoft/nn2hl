package operators

import chisel3._

import operators.common.RequantizeLane
import interfaces.TensorStreamIO

/** One-stage pipelined requantization of one stream element. */
class Requantize(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

  val lane = Module(new RequantizeLane(inputWidth, outputWidth, scale, outputZeroPoint))

  val laneValidReg = Reg(Bool())
  val lastReg = Reg(Bool())

  io.in.ready := lane.io.in.ready
  io.out.valid := lane.io.out.valid

  val inputFire = io.in.valid && io.in.ready
  val outputFire = io.out.valid && io.out.ready

  lane.io.in.bits := io.in.bits.data(0)
  lane.io.in.valid := inputFire
  io.out.bits.data(0) := lane.io.out.bits
  lane.io.out.ready := outputFire

  when(inputFire) {
    laneValidReg := io.in.bits.laneValid(0)
    lastReg := io.in.bits.last
  }

  io.out.bits.laneValid(0) := laneValidReg
  io.out.bits.last := lastReg
}
