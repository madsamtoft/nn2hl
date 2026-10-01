package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.common.MACArray
import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream.{counterWidth, laneAddress}
import config.HardwareConfig._
/** Stream-fed arithmetic. Counters below index parameter memories only.
  * Activation traversal and padding are supplied by PipelineControl.
  */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
           padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)
  require(parallelism > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  private val outputPlaneSize = outputHeight * outputWidth
  private val totalOutputs = outChannels * outputPlaneSize

  val io = IO(new TraversalOperatorIO(parallelism, activationBitWidth, accumulatorBitWidth))

  val readOperands :: accumulate :: waitMacResult :: Nil = Enum(3)
  val state = RegInit(readOperands)

  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  private val operands = Reg(chiselTypeOf(io.in.bits))
  io.in.ready := state === readOperands
  private val readFire = io.in.fire
  when(readFire) { operands := io.in.bits }
  private val firstAcc = operands.first
  private val lastAcc = operands.endGroup
  private val finalOutputBeat = operands.last

  // Parameter memories.
  val weightMem = SyncReadMem(outChannels * inChannels * kernelSize * kernelSize, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))
  for (lane <- 0 until parallelism) {
    val output = laneAddress(outputIndex, lane, totalOutputs)
    val outChannel = output.safeIndex / outputPlaneSize.U
    val weightAddress = ((outChannel * inChannels.U + inChannel) * kernelSize.U + kernelY) * kernelSize.U + kernelX
    weightRead(lane) := weightMem.read(weightAddress, readFire && io.in.bits.laneValid(lane)).asSInt
    biasRead(lane) := biasMem.read(outChannel, readFire && io.in.bits.first && io.in.bits.laneValid(lane)).asSInt
  }

  when(state === accumulate && firstAcc) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  // MAC array
  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult && io.out.ready
  macArray.io.in.bits.first := firstAcc
  macArray.io.in.bits.last := lastAcc

  for (lane <- 0 until parallelism) {
    macArray.io.in.bits.laneValid(lane) := operands.laneValid(lane)
    macArray.io.in.bits.x(lane) := operands.data(lane)
    macArray.io.in.bits.y(lane) := Mux(operands.laneValid(lane), weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  // Controller
  switch(state) {
    // Accept the next traversal beat and launch its parameter reads.
    is(readOperands) {
      when(readFire) {
        state := accumulate
      }
    }

    is(accumulate) {
      when(macArray.io.in.fire) {
        assert(firstAcc === (inChannel === 0.U && kernelY === 0.U && kernelX === 0.U), "Parameter sequence must start with its input group")
        assert(lastAcc === (inChannel === (inChannels - 1).U && kernelY === (kernelSize - 1).U && kernelX === (kernelSize - 1).U), "Parameter sequence must end with its input group")
        when(lastAcc) {
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := waitMacResult
        }.otherwise {
          when(kernelX === (kernelSize - 1).U) {
            kernelX := 0.U
            when(kernelY === (kernelSize - 1).U) {
              kernelY := 0.U
              inChannel := inChannel + 1.U
            }.otherwise { kernelY := kernelY + 1.U }
          }.otherwise { kernelX := kernelX + 1.U }
          state := readOperands
        }
      }
    }

    // MACArray holds the completed output until the downstream module accepts it.
    is(waitMacResult) {
      when(io.out.fire) {

        when(finalOutputBeat) {
          outputIndex := 0.U
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readOperands

        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readOperands
        }
      }
    }
  }
  StreamChecks.assertStable(io.out)
}
