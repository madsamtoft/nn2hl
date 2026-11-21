package operators

import chisel3._
import chisel3.util._
import operators.common.MAC
import interfaces.{TraversalOperatorIO, StreamChecks, ScalarParameterResponse}
import stream.TensorStream.counterWidth
import config.HardwareConfig._

/** One reused MAC accepts one tap per clock when the destination is ready.
  * The input register aligns activation/flags with synchronous parameter reads.
  * The completed MAC result is consumed while the next window starts.
  * last marks the final assigned window, independent of its global identity.
  */
class Conv(taps: Int) extends Module {
  require(taps > 0)
  require(activationBitWidth == weightBitWidth)
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val parameters = IO(Input(new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  private val tapIndex = RegInit(0.U(counterWidth(taps).W))

  private val operands = Reg(chiselTypeOf(io.in.bits))
  private val operandsValid = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  private val resultLast = RegInit(false.B)
  private val resultLaneValid = RegInit(false.B)

  // Holds the active reduction's bias.
  private val groupBias = RegInit(0.S(biasBitWidth.W))
  // Holds the completed reduction's bias through output acceptance.
  private val resultBias = RegInit(0.S(biasBitWidth.W))

  private val step = !resultValid || io.out.ready
  io.in.ready := step
  val weightRead = parameters.weight
  val biasRead = parameters.bias

  private val parametersHeld = RegInit(false.B)
  private val savedWeight = Reg(SInt(weightBitWidth.W))
  private val savedBias = Reg(SInt(biasBitWidth.W))
  private val capture = operandsValid && !step && !parametersHeld

  // Preserve a parameter response if output backpressure freezes its operand.
  when(capture) {
    savedWeight := weightRead
    savedBias := biasRead
    parametersHeld := true.B
  }
  private val weight = Mux(parametersHeld, savedWeight, weightRead)
  private val bias = Mux(parametersHeld, savedBias, biasRead)
  private val activation = operands.data(0)
  private val macEnable = step && operandsValid && operands.laneValid(0)
  private val startGroup = step && operandsValid && operands.first
  private val finishGroup = step && operandsValid && operands.endGroup

  val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))
  mac.io.xInput := activation
  mac.io.yInput := weight
  mac.io.first := operands.first
  mac.io.enable := macEnable

  io.out.valid := resultValid
  io.out.bits.data(0) := mac.io.result + resultBias.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := resultLaneValid
  io.out.bits.last := resultLast

  when(step) {
    parametersHeld := false.B
    operandsValid := io.in.fire

    when(io.in.fire) {
      operands := io.in.bits
    }

    resultValid := operandsValid && operands.endGroup
  }

  when(startGroup) {
    groupBias := bias
  }

  when(finishGroup) {
    resultBias := Mux(operands.first, bias, groupBias)
    resultLaneValid := operands.laneValid(0)
    resultLast := operands.last
  }

  when(io.in.fire) {
    assert(io.in.bits.laneValid(0), "Convolution tap must have one valid lane")
    assert(io.in.bits.first === (tapIndex === 0.U), "Incorrect first tap flag")
    assert(io.in.bits.endGroup === (tapIndex === (taps - 1).U), "Incorrect final tap flag")
    assert(!io.in.bits.last || io.in.bits.endGroup, "Lane final must end a reduction")
    tapIndex := Mux(io.in.bits.endGroup, 0.U, tapIndex + 1.U)
  }

  StreamChecks.assertStable(io.out)
}
