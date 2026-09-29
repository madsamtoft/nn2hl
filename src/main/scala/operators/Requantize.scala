package operators

import chisel3._

import operators.common.RequantizeLane
import interfaces.TensorStreamIO
import stream.TensorStream

/** Combinational lane-wise requantization with stream backpressure. */
class Requantize(parallelism: Int, inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int) extends Module {
  require(parallelism > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))
  val lanes = Seq.fill(parallelism) { Module(new RequantizeLane(inputWidth, outputWidth, scale, outputZeroPoint)) }
  TensorStream.connectCombinational(io.in, io.out)
  for (lane <- 0 until parallelism) {
    lanes(lane).io.in := io.in.bits.data(lane)
    io.out.bits.data(lane) := lanes(lane).io.out
  }
}
