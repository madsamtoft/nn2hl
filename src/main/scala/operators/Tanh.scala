package operators

import chisel3._

import operators.common.QuantizedMath._
import interfaces.{TensorStreamIO, TensorStreamPort}
import stream.TensorStream

/** Applies quantized tanh to one stream element. */
class Tanh(inputWidth: Int, outputWidth: Int, inputScale: Double, outputScale: Double,
           inputZeroPoint: Int = 0, outputZeroPoint: Int = 0) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)

  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

  val table = generateTanh(inputWidth, outputWidth, inputScale, outputScale, inputZeroPoint, outputZeroPoint)
  val lut = VecInit(table.map(_.S(outputWidth.W)))

  val result = Wire(new TensorStreamPort(1, outputWidth))
  result.valid := io.in.valid
  io.in.ready := result.ready
  result.bits.laneValid := io.in.bits.laneValid
  result.bits.last := io.in.bits.last

  val index = io.in.bits.data(0).asUInt ^ (BigInt(1) << (inputWidth - 1)).U
  result.bits.data(0) := lut(index)
  io.out <> TensorStream.registered(result, 1, outputWidth)
}
