package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper.RequantizeLane
import operators.operatorHelper.StreamTypes._

/** Combinational lane-wise requantization with Decoupled backpressure. */
class Requantize(parallelism: Int, inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int) extends Module {
  require(parallelism > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, inputWidth)))
    val out = Decoupled(new TensorBeat(parallelism, outputWidth))
  })

  val lanes = Seq.fill(parallelism) { Module(new RequantizeLane(inputWidth, outputWidth, scale, outputZeroPoint)) }

  io.in.ready := io.out.ready
  io.out.valid := io.in.valid
  io.out.bits.laneValid := io.in.bits.laneValid
  io.out.bits.last := io.in.bits.last

  for (lane <- 0 until parallelism) {
    lanes(lane).io.in := io.in.bits.data(lane)
    io.out.bits.data(lane) := lanes(lane).io.out
  }
}
