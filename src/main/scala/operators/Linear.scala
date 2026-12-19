package operators

import chisel3._
import chisel3.util._
import interfaces.{TraversalOperatorIO, StreamChecks, ScalarParameterResponse}
import stream.TensorStream.counterWidth
import operators.common.MAC
import config.HardwareConfig._

/** Scalar dot-product arithmetic. Traversal and parameter addressing are external.
  * last marks the final assigned neuron, independent of its global identity.
  */
class Linear(inFeatures: Int, sharedMac: Boolean = false) extends Module {
  require(inFeatures > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))

  private val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  private val inputComplete = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  io.in.ready := !inputComplete

  val parameters = IO(Input(new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  val requestFeature = IO(Output(UInt(counterWidth(inFeatures).W)))

  requestFeature := inFeature
  when(io.in.fire) {
    assert(io.in.bits.first === (inFeature === 0.U), "Parameter sequence must start with its input group")
    assert(io.in.bits.endGroup === (inFeature === (inFeatures - 1).U), "Parameter sequence must end with its input group")
    inFeature := Mux(io.in.bits.endGroup, 0.U, inFeature + 1.U)
    when(io.in.bits.endGroup) { inputComplete := true.B }
  }

  // The feature advances alongside its synchronous ROM read. Capture the
  // response before the MAC so a new feature can launch on the same clock.
  private val operands = RegEnable(io.in.bits, io.in.fire)
  private val responseValid = RegNext(io.in.fire, false.B)
  private val macOperands = RegEnable(operands, responseValid)
  private val weightReg = RegEnable(parameters.weight, responseValid)
  private val macPending = RegNext(responseValid, false.B)
  private val biasReg = RegEnable(parameters.bias, responseValid && operands.first)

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
  macPort.x := macOperands.data(0)
  macPort.y := weightReg
  macPort.enable := macPending && macOperands.laneValid(0)
  macPort.first := macOperands.first

  io.out.valid := resultValid
  io.out.bits.data(0) := macPort.result + biasReg.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := macOperands.laneValid(0)
  io.out.bits.last := macOperands.last

  when(macPending && macOperands.endGroup) { resultValid := true.B }
  when(io.out.fire) {
    resultValid := false.B
    inputComplete := false.B
  }

  StreamChecks.assertStable(io.out)
}
