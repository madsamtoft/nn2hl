package operators

import chisel3._
import chisel3.util._
import interfaces.{TraversalOperatorIO, StreamChecks, ScalarParameterResponse, LinearParameterProgress}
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

  val readOperands :: accumulate :: drainMac :: waitMacResult :: Nil = Enum(4)
  val state = RegInit(readOperands)

  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  private val operands = Reg(chiselTypeOf(io.in.bits))
  io.in.ready := state === readOperands
  private val readFire = io.in.fire
  when(readFire) { operands := io.in.bits }
  private val firstAcc = operands.first
  private val lastAcc = operands.endGroup
  private val finalOutputPacket = operands.last

  val parameters = IO(Input(new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  val parameterProgress = IO(Output(new LinearParameterProgress(inFeatures)))
  parameterProgress.valid := state === accumulate
  parameterProgress.feature := inFeature
  parameterProgress.last := finalOutputPacket
  val weightRead = parameters.weight
  val biasRead = parameters.bias
  // First accumulated operand initializes bias before waitMacResult exposes it.
  val biasReg = Reg(SInt(biasBitWidth.W))

  // Bias arrives one cycle after the first read request.
  when(state === accumulate && firstAcc) {
    biasReg := biasRead
  }

  // Accepted stream values are registered alongside the synchronous parameter reads.
  // Capture the ROM response on the alternate feature clock. The held operands
  // remain available until the next acceptance, which may coincide with the MAC
  // commit. Only the final feature needs a drain clock before exposing its sum.
  private val weightReg = RegEnable(weightRead, state === accumulate)
  private val macPending = RegNext(state === accumulate && operands.laneValid(0), false.B)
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
  macPort.x := operands.data(0)
  macPort.y := weightReg
  macPort.enable := macPending
  macPort.first := firstAcc

  io.out.valid := state === waitMacResult
  io.out.bits.data(0) := macPort.result + biasReg.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := operands.laneValid(0)
  io.out.bits.last := finalOutputPacket

  // Controller
  switch(state) {
    // Accept the next traversal packet and launch its parameter reads.
    is(readOperands) {
      when(readFire) {
        state := accumulate
      }
    }

    // Consume the input feature and corresponding weights
    is(accumulate) {
      assert(firstAcc === (inFeature === 0.U), "Parameter sequence must start with its input group")
      assert(lastAcc === (inFeature === (inFeatures - 1).U), "Parameter sequence must end with its input group")
      when(lastAcc) {
        inFeature := 0.U
        state := drainMac
      }.otherwise {
        inFeature := inFeature + 1.U
        state := readOperands
      }
    }

    is(drainMac) {
      state := waitMacResult
    }

    // Hold completed outputs until downstream accepts them.
    is(waitMacResult) {
      when(io.out.fire) {
        state := readOperands
      }
    }
  }
  StreamChecks.assertStable(io.out)
}
