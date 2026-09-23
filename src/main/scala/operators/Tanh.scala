package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes._
import operators.operatorHelper.TanhLUT

/** Applies quantized tanh independently to every valid stream lane. */
class Tanh(parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double, outputScale: Double,
           inputZeroPoint: Int = 0, outputZeroPoint: Int = 0) extends Module {
  require(parallelism > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, inputWidth)))
    val out = Decoupled(new TensorBeat(parallelism, outputWidth))
  })

  val table = TanhLUT.generate(inputWidth, outputWidth, inputScale, outputScale, inputZeroPoint, outputZeroPoint)
  val lut = VecInit(table.map(_.S(outputWidth.W)))

  io.in.ready := io.out.ready
  io.out.valid := io.in.valid
  io.out.bits.laneValid := io.in.bits.laneValid
  io.out.bits.last := io.in.bits.last

  for (lane <- 0 until parallelism) {
    val index = io.in.bits.data(lane).asUInt ^ (BigInt(1) << (inputWidth - 1)).U
    io.out.bits.data(lane) := lut(index)
  }
}