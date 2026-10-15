package operators

import chisel3._
import chisel3.util._
import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream.counterWidth
import operators.common.MAC
import config.HardwareConfig._
import memory.ParameterMemory
/** Stream-fed arithmetic. Counters below index parameter memories only.
  * Activation traversal and padding are supplied by the layer.
  */
class Linear(inFeatures: Int, outFeatures: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))

  val readOperands :: accumulate :: drainMac :: waitMacResult :: Nil = Enum(4)
  val state = RegInit(readOperands)

  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  private val operands = Reg(chiselTypeOf(io.in.bits))
  io.in.ready := state === readOperands
  private val readFire = io.in.fire
  when(readFire) { operands := io.in.bits }
  private val firstAcc = operands.first
  private val lastAcc = operands.endGroup
  private val finalOutputBeat = operands.last

  // Parameter memories.
  val weightMem = Module(new ParameterMemory(weightBitWidth, outFeatures * inFeatures, weightFile))
  val biasMem = Module(new ParameterMemory(biasBitWidth, outFeatures, biasFile))
  weightMem.io.clock := clock
  biasMem.io.clock := clock

  val weightAddress = if (isPow2(inFeatures) || outFeatures == 1) {
    // A power-of-two row stride reduces to disjoint channel/feature bits;
    // a single row already has its address in inFeature. Keep those cases.
    outputIndex * inFeatures.U + inFeature
  } else {
    // Other row strides synthesize a constant multiplier plus an adder.
    // Advance with the existing feature counter after consuming the accepted
    // operand. This prepares the next read without sharing the RAM read enable,
    // which would let synthesis replicate the counter across the ROM banks.
    val address = RegInit(0.U(counterWidth(outFeatures * inFeatures).W))
    when(state === accumulate) {
      address := Mux(finalOutputBeat, 0.U, address + 1.U)
    }
    address
  }
  weightMem.io.enable := readFire && io.in.bits.laneValid(0)
  weightMem.io.address := weightAddress
  biasMem.io.enable := readFire && io.in.bits.first && io.in.bits.laneValid(0)
  biasMem.io.address := outputIndex
  val weightRead = weightMem.io.data.asSInt
  val biasRead = biasMem.io.data.asSInt
  val biasReg = RegInit(0.S(biasBitWidth.W))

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
  val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))
  mac.io.xInput := operands.data(0)
  mac.io.yInput := weightReg
  mac.io.enable := macPending
  mac.io.first := firstAcc

  io.out.valid := state === waitMacResult
  io.out.bits.data(0) := mac.io.result + biasReg.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := operands.laneValid(0)
  io.out.bits.last := finalOutputBeat

  // Controller
  switch(state) {
    // Accept the next traversal beat and launch its parameter reads.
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
        outputIndex := Mux(finalOutputBeat, 0.U, outputIndex + 1.U)
        state := readOperands
      }
    }
  }
  StreamChecks.assertStable(io.out)
}
