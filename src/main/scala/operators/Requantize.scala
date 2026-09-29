package operators

import chisel3._

import operators.common.RequantizeLane
import interfaces.TensorStreamIO

/** One-stage pipelined lane-wise requantization with stream backpressure. */
class Requantize(parallelism: Int, inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int) extends Module {
  require(parallelism > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val lanes = Seq.fill(parallelism) {
    Module(new RequantizeLane(inputWidth, outputWidth, scale, outputZeroPoint))
  }

  val laneValidReg = Reg(Vec(parallelism, Bool()))
  val lastReg = Reg(Bool())

  val allInReady = lanes.map(_.io.in.ready).reduce(_ && _)
  val allOutValid = lanes.map(_.io.out.valid).reduce(_ && _)

  io.in.ready := allInReady
  io.out.valid := allOutValid

  val inputFire = io.in.valid && io.in.ready
  val outputFire = io.out.valid && io.out.ready

  for (lane <- 0 until parallelism) {
    lanes(lane).io.in.bits := io.in.bits.data(lane)
    lanes(lane).io.in.valid := inputFire

    io.out.bits.data(lane) := lanes(lane).io.out.bits
    lanes(lane).io.out.ready := outputFire
  }

  when(inputFire) {
    laneValidReg := io.in.bits.laneValid
    lastReg := io.in.bits.last
  }

  io.out.bits.laneValid := laneValidReg
  io.out.bits.last := lastReg

  for (lane <- 1 until parallelism) {
    assert(lanes(lane).io.in.ready === lanes.head.io.in.ready)
    assert(lanes(lane).io.out.valid === lanes.head.io.out.valid)
  }
}