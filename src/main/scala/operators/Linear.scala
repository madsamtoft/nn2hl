package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.operatorHelper.MACArray
import operators.operatorHelper.StreamTypes._
import operators.operatorHelper.TensorCollector
import topHelper.DataTypes._

/** Sequential fully connected layer with streamed tensor input and output. */
class Linear(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(parallelism > 0)

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, activationBitWidth)))
    val out = Decoupled(new TensorBeat(parallelism, accumulatorBitWidth))
  })

  val loadInput :: readParameters :: accumulate :: waitMacResult :: Nil = Enum(4)
  val state = RegInit(loadInput)

  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  val inputCollector = Module(new TensorCollector(inFeatures, parallelism, activationBitWidth))

  inputCollector.io.in.valid := io.in.valid && state === loadInput
  inputCollector.io.in.bits := io.in.bits
  io.in.ready := state === loadInput && inputCollector.io.in.ready

  val inputData = inputCollector.io.data
  val finalOutputBeat = outputIndex +& parallelism.U >= outFeatures.U

  inputCollector.io.release := state === waitMacResult && io.out.fire && finalOutputBeat

  val weightMem = SyncReadMem(outFeatures * inFeatures, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outFeatures, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))

  for (lane <- 0 until parallelism) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U
    val safeOutIndex = Mux(validLane, outIndex, 0.U)
    val weightAddress = safeOutIndex * inFeatures.U + inFeature
    weightRead(lane) := weightMem.read(weightAddress, state === readParameters && validLane).asSInt
    biasRead(lane) := biasMem.read(safeOutIndex, state === readParameters && inFeature === 0.U && validLane).asSInt
  }

  when(state === accumulate && inFeature === 0.U) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult && io.out.ready
  macArray.io.in.bits.first := inFeature === 0.U
  macArray.io.in.bits.last := inFeature === (inFeatures - 1).U

  for (lane <- 0 until parallelism) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U

    macArray.io.in.bits.laneValid(lane) := validLane
    macArray.io.in.bits.x(lane) := inputData(inFeature)
    macArray.io.in.bits.y(lane) := Mux(validLane, weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  switch(state) {
    is(loadInput) {
      when(inputCollector.io.complete) {
        outputIndex := 0.U
        inFeature := 0.U
        state := readParameters
      }
    }

    is(readParameters) {
      state := accumulate
    }

    is(accumulate) {
      when(macArray.io.in.fire) {
        when(inFeature === (inFeatures - 1).U) {
          inFeature := 0.U
          state := waitMacResult
        }.otherwise {
          inFeature := inFeature + 1.U
          state := readParameters
        }
      }
    }

    is(waitMacResult) {
      when(io.out.fire) {
        when(finalOutputBeat) {
          state := loadInput
        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          inFeature := 0.U
          state := readParameters
        }
      }
    }
  }
}