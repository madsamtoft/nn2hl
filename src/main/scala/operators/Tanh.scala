package operators

import chisel3._
import memory.{TensorStream, TensorStreamIO}

import operators.helper.TanhLUT

/** Applies quantized tanh independently to every valid stream lane. */
class Tanh(parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double, outputScale: Double,
           inputZeroPoint: Int = 0, outputZeroPoint: Int = 0) extends Module {
  require(parallelism > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)

  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val table = TanhLUT.generate(inputWidth, outputWidth, inputScale, outputScale, inputZeroPoint, outputZeroPoint)
  val lut = VecInit(table.map(_.S(outputWidth.W)))

  TensorStream.connectCombinational(io.in, io.out)

  for (lane <- 0 until parallelism) {
    val index = io.in.bits.data(lane).asUInt ^ (BigInt(1) << (inputWidth - 1)).U
    io.out.bits.data(lane) := lut(index)
  }
}
