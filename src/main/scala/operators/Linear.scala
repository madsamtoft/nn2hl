package operators

import chisel3._
import chisel3.util._
import interfaces.{TraversalOperatorIO, StreamChecks, ScalarParameterResponse, LinearParameterProgress}
import stream.TensorStream.counterWidth
import operators.common.MAC
import config.HardwareConfig._

/** One scalar dot-product MAC accepts a feature every clock when output space
  * is available. Registered operands align with synchronous parameter responses;
  * a completed neuron may leave while the next neuron starts accumulating.
  */
class Linear(inFeatures: Int) extends Module {
  require(inFeatures > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val parameters = IO(Input(new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  val parameterProgress = IO(Output(new LinearParameterProgress(inFeatures)))
  private val feature = RegInit(0.U(counterWidth(inFeatures).W))
  private val operands = Reg(chiselTypeOf(io.in.bits))
  private val operandsValid = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  private val resultLast = RegInit(false.B)
  private val resultLaneValid = RegInit(false.B)
  private val groupBias = RegInit(0.S(biasBitWidth.W))
  private val resultBias = RegInit(0.S(biasBitWidth.W))
  private val step = !resultValid || io.out.ready
  io.in.ready := step && !reset.asBool
  // Parameter addresses advance on acceptance, so the next enabled read already
  // has its own feature/neuron address even during consecutive input transfers.
  parameterProgress.valid := io.in.fire
  parameterProgress.feature := feature
  parameterProgress.last := io.in.bits.last

  private val parametersHeld = RegInit(false.B)
  private val savedWeight = Reg(SInt(weightBitWidth.W))
  private val savedBias = Reg(SInt(biasBitWidth.W))
  when(operandsValid && !step && !parametersHeld) {
    savedWeight := parameters.weight
    savedBias := parameters.bias
    parametersHeld := true.B
  }
  private val weight = Mux(parametersHeld, savedWeight, parameters.weight)
  private val bias = Mux(parametersHeld, savedBias, parameters.bias)
  val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))
  mac.io.xInput := operands.data(0)
  mac.io.yInput := weight
  mac.io.first := operands.first
  mac.io.enable := step && operandsValid && operands.laneValid(0)
  io.out.valid := resultValid
  io.out.bits.data(0) := mac.io.result + resultBias.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := resultLaneValid
  io.out.bits.last := resultLast

  when(step) {
    parametersHeld := false.B
    operandsValid := io.in.fire
    when(io.in.fire) { operands := io.in.bits }
    resultValid := operandsValid && operands.endGroup
    when(operandsValid) {
      when(operands.first) { groupBias := bias }
      when(operands.endGroup) {
        resultBias := Mux(operands.first, bias, groupBias)
        resultLaneValid := operands.laneValid(0)
        resultLast := operands.last
      }
    }
  }
  when(io.in.fire) {
    assert(io.in.bits.first === (feature === 0.U), "Parameter sequence must start with its input group")
    assert(io.in.bits.endGroup === (feature === (inFeatures - 1).U), "Parameter sequence must end with its input group")
    assert(!io.in.bits.last || io.in.bits.endGroup, "Lane final must end a reduction")
    feature := Mux(io.in.bits.endGroup, 0.U, feature + 1.U)
  }
  StreamChecks.assertStable(io.out)
}
