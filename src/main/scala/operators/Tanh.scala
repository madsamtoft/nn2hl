package operators

import chisel3._

import operators.common.QuantizedMath._
import interfaces.TensorStreamIO
import stream.TensorStream

/** Applies quantized tanh to one stream element. */
class Tanh(inputWidth: Int, outputWidth: Int, inputScale: Double, outputScale: Double,
           inputZeroPoint: Int = 0, outputZeroPoint: Int = 0) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)

  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

  val table = generateTanh(inputWidth, outputWidth, inputScale, outputScale, inputZeroPoint, outputZeroPoint)
  val lut = VecInit(table.map(_.S(outputWidth.W)))

  TensorStream.connectCombinational(io.in, io.out)

  val index = io.in.bits.data(0).asUInt ^ (BigInt(1) << (inputWidth - 1)).U
  io.out.bits.data(0) := lut(index)
}
