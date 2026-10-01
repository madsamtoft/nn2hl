package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream.{counterWidth, laneAddress}
import operators.common.MACArray
import config.HardwareConfig._
/** Stream-fed arithmetic. Counters below index parameter memories only.
  * Activation traversal and padding are supplied by PipelineControl.
  */
class Linear(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(parallelism > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val io = IO(new TraversalOperatorIO(parallelism, activationBitWidth, accumulatorBitWidth))

  val readOperands :: accumulate :: waitMacResult :: Nil = Enum(3)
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
  val weightMem = SyncReadMem(outFeatures * inFeatures, UInt(weightBitWidth.W))

  val biasMem = SyncReadMem(outFeatures, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)

  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))

  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))
  for (lane <- 0 until parallelism) {
    val output = laneAddress(outputIndex, lane, outFeatures)
    val weightAddress = output.safeIndex * inFeatures.U + inFeature
    weightRead(lane) := weightMem.read(weightAddress, readFire && io.in.bits.laneValid(lane)).asSInt
    biasRead(lane) := biasMem.read(output.safeIndex, readFire && io.in.bits.first && io.in.bits.laneValid(lane)).asSInt
  }

  // Bias arrives one cycle after the first read request.
  when(state === accumulate && firstAcc) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  // MAC array
  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))

  // Accepted stream values are registered alongside the synchronous parameter reads.
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := (state === waitMacResult) && io.out.ready
  macArray.io.in.bits.first := firstAcc
  macArray.io.in.bits.last := lastAcc

  for (lane <- 0 until parallelism) {
    macArray.io.in.bits.laneValid(lane) := operands.laneValid(lane)
    macArray.io.in.bits.x(lane) := operands.data(lane)
    macArray.io.in.bits.y(lane) := Mux(operands.laneValid(lane), weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := (state === waitMacResult) && macArray.io.out.valid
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
      when(macArray.io.in.fire) {
        assert(firstAcc === (inFeature === 0.U), "Parameter sequence must start with its input group")
        assert(lastAcc === (inFeature === (inFeatures - 1).U), "Parameter sequence must end with its input group")
        when(lastAcc) {
          inFeature := 0.U
          state := waitMacResult
        }.otherwise {
          inFeature := inFeature + 1.U
          state := readOperands
        }
      }
    }

    // Hold completed outputs until downstream accepts them.
    is(waitMacResult) {
      when(io.out.fire) {
        when(finalOutputBeat) {
          outputIndex := 0.U
          inFeature := 0.U
          state := readOperands
        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          inFeature := 0.U
          state := readOperands
        }
      }
    }
  }
  StreamChecks.assertStable(io.out)
}
