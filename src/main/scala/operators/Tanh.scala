package operators

import chisel3._
import operators.helper._

/** Applies a quantized hyperbolic tangent activation element-wise using a lookup table.
 *
 * Input/output tensors use:
 *   input:  [element]
 *   output: [element]
 *
 * The lookup table is generated at elaboration time from the input and output
 * quantization parameters. Each possible signed input value maps to a quantized
 * approximation of tanh using:
 *
 *   realInput  = (input - inputZeroPoint) * inputScale
 *   realOutput = tanh(realInput)
 *   output     = round(realOutput / outputScale) + outputZeroPoint
 *
 * The resulting output is clamped to the range representable by outputBitWidth.
 * The implementation is fully combinational, with one lookup performed for each
 * input element.
 */
class Tanh(
            numElements: Int,
            inputBitWidth: Int,
            outputBitWidth: Int,
            inputScale: Double,
            outputScale: Double,
            inputZeroPoint: Int = 0,
            outputZeroPoint: Int = 0
          ) extends Module {
  require(numElements > 0)
  require(inputBitWidth > 0 && outputBitWidth > 0)

  val io = IO(new Bundle {
    val in = Input(Vec(numElements, SInt(inputBitWidth.W)))
    val out = Output(Vec(numElements, SInt(outputBitWidth.W)))
  })

  val table = TanhLUT.generate(
    inputBitWidth,
    outputBitWidth,
    inputScale,
    outputScale,
    inputZeroPoint,
    outputZeroPoint
  )

  val lut = VecInit(table.map(_.S(outputBitWidth.W)))

  for (i <- 0 until numElements) {
    val index = io.in(i).asUInt ^ (1 << (inputBitWidth - 1)).U
    io.out(i) := lut(index)
  }
}