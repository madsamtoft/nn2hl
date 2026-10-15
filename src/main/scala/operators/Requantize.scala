package operators

import chisel3._

import config.NumericalPrecision
import operators.common.QuantizedMath.clampSigned
import interfaces.TensorStreamIO

/** Requantization with an elastic input register ahead of the DSP arithmetic. */
class Requantize(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int,
                 fractionalBits: Int = NumericalPrecision.Default.requantizeFractionalBits,
                 inputZeroPoint: Int = 0) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)
  require(fractionalBits >= 2)

  private val multiplier = BigInt(Math.round(scale * (1L << fractionalBits)))
  private val multiplierWidth = multiplier.bitLength + 1

  require(multiplier > 0, s"Scale $scale is too small to represent")

  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

  // TensorMemory's SyncReadMem response is registered by the BRAM, but it used
  // to feed the multiplier in the same cycle.  This elastic register makes the
  // memory-to-arithmetic boundary explicit while retaining one input per cycle.
  val inputValidReg = RegInit(false.B)
  val inputDataReg = Reg(SInt(inputWidth.W))
  val inputLaneValidReg = RegInit(false.B)
  val inputLastReg = RegInit(false.B)

  private val centered = if (inputZeroPoint == 0) inputDataReg else inputDataReg -& inputZeroPoint.S
  val product = centered * multiplier.S(multiplierWidth.W)

  // Retain the integer part and the exact rounding decisions only.
  private val extendedProduct = product.pad(math.max(product.getWidth, fractionalBits + 1))
  private val integerPart = (extendedProduct >> fractionalBits).asSInt
  private val guard = extendedProduct(fractionalBits - 1)
  private val sticky = extendedProduct(fractionalBits - 2, 0).orR
  private val integerReg = Reg(chiselTypeOf(integerPart))
  private val roundUpReg = Reg(Bool())
  val validReg = RegInit(false.B)

  val arithmeticReady = !validReg || io.out.ready
  val inputReady = !inputValidReg || arithmeticReady
  io.in.ready := inputReady
  io.out.valid := validReg

  when(inputReady) {
    inputValidReg := io.in.valid
    when(io.in.valid) {
      inputDataReg := io.in.bits.data(0)
      inputLaneValidReg := io.in.bits.laneValid(0)
      inputLastReg := io.in.bits.last
    }
  }

  when(arithmeticReady) {
    validReg := inputValidReg
    when(inputValidReg) {
      integerReg := integerPart
      roundUpReg := guard && (sticky || integerPart(0))
    }
  }

  // Advance tensor metadata with the arithmetic stage so both hold the same
  // beat under downstream backpressure.
  val outputLaneValidReg = RegInit(false.B)
  val outputLastReg = RegInit(false.B)
  when(arithmeticReady) {
    outputLaneValidReg := inputLaneValidReg
    outputLastReg := inputLastReg
  }

  val rounded = integerReg +& Mux(roundUpReg, 1.S, 0.S)
  val shifted = rounded +& outputZeroPoint.S

  io.out.bits.data(0) := clampSigned(shifted, outputWidth)
  io.out.bits.laneValid(0) := outputLaneValidReg
  io.out.bits.last := outputLastReg
}
