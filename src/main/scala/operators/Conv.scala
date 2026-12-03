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
class Conv(taps: Int, pipelineParameters: Boolean = false, sharedMac: Boolean = false) extends Module {
  require(taps > 0)
  require(activationBitWidth == weightBitWidth)
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val parameters = IO(Input(new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  private val tapIndex = RegInit(0.U(counterWidth(taps).W))

  private val operands = Reg(chiselTypeOf(io.in.bits))
  private val operandsValid = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  private val resultLast = Reg(Bool())
  private val resultLaneValid = Reg(Bool())

  // First accepted tap initializes the reduction bias; resultValid owns output metadata.
  // Holds the active reduction's bias.
  private val groupBias = Reg(SInt(biasBitWidth.W))
  // Holds the completed reduction's bias through output acceptance.
  private val resultBias = Reg(SInt(biasBitWidth.W))

  private val step = !resultValid || io.out.ready
  // The optional compute token holds a complete operand and its synchronous
  // parameter response. ROM selection and stalled-response muxing end here,
  // before the MAC/bias datapath; no arithmetic unit is duplicated.
  private val computeValid = if (pipelineParameters) Some(RegInit(false.B)) else None
  private val computeReady = computeValid.map(v => !v || step).getOrElse(step)
  io.in.ready := (if (pipelineParameters) !operandsValid || computeReady else step)
  val weightRead = parameters.weight
  val biasRead = parameters.bias

  private val parametersHeld = RegInit(false.B)
  private val savedWeight = Reg(SInt(weightBitWidth.W))
  private val savedBias = Reg(SInt(biasBitWidth.W))
  private val capture = operandsValid && !computeReady && !parametersHeld

  // Preserve a parameter response if output backpressure freezes its operand.
  when(capture) {
    savedWeight := weightRead
    savedBias := biasRead
    parametersHeld := true.B
  }
  private val selectedWeight = Mux(parametersHeld, savedWeight, weightRead)
  private val selectedBias = Mux(parametersHeld, savedBias, biasRead)
  private val computeOperands = if (pipelineParameters) RegEnable(operands, computeReady && operandsValid) else operands
  private val weight = if (pipelineParameters) RegEnable(selectedWeight, computeReady && operandsValid) else selectedWeight
  private val bias = if (pipelineParameters) RegEnable(selectedBias, computeReady && operandsValid) else selectedBias
  private val valid = computeValid.getOrElse(operandsValid)
  private val activation = computeOperands.data(0)
  private val macEnable = step && valid && computeOperands.laneValid(0)
  private val startGroup = step && valid && computeOperands.first
  private val finishGroup = step && valid && computeOperands.endGroup
  computeValid.foreach { v => when(computeReady) { v := operandsValid } }

  val shared = if (sharedMac) Some(IO(new interfaces.SharedMacPort)) else None
  val macPort = Wire(new interfaces.SharedMacPort)
  shared match {
    case Some(port) => port <> macPort
    case None =>
      val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))
      mac.io.xInput := macPort.x
      mac.io.yInput := macPort.y
      mac.io.enable := macPort.enable
      mac.io.first := macPort.first
      macPort.result := mac.io.result
  }
  macPort.x := activation
  macPort.y := weight
  macPort.first := computeOperands.first
  macPort.enable := macEnable

  io.out.valid := resultValid
  io.out.bits.data(0) := macPort.result + resultBias.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := resultLaneValid
  io.out.bits.last := resultLast

  when(computeReady) { parametersHeld := false.B }
  when(io.in.ready) {
    operandsValid := io.in.fire

    when(io.in.fire) {
      operands := io.in.bits
    }
  }
  when(step) { resultValid := valid && computeOperands.endGroup }

  when(startGroup) {
    groupBias := bias
  }

  when(finishGroup) {
    resultBias := Mux(computeOperands.first, bias, groupBias)
    resultLaneValid := computeOperands.laneValid(0)
    resultLast := computeOperands.last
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
