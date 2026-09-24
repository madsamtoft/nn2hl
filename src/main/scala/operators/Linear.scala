package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.helper.{MACArray, TensorStreamIO}
import memory.PingPongTensorBuffer
import operators.helper.TensorStream.{counterWidth, finalBeat, laneAddress}
import topHelper.DataTypes._

/** Sequential fully connected layer with streamed tensor input and output. */
class Linear(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(parallelism > 0)

  val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

  val loadInput :: readParameters :: readInputs :: accumulate :: waitMacResult :: Nil = Enum(5)
  val state = RegInit(loadInput)

  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  val inputCollector = Module(new PingPongTensorBuffer(inFeatures, parallelism, activationBitWidth, 1))

  inputCollector.io.in.valid := io.in.valid
  inputCollector.io.in.bits := io.in.bits
  io.in.ready := inputCollector.io.in.ready

  inputCollector.io.readEnable := state === readParameters || state === readInputs
  inputCollector.io.readAddress(0) := inFeature
  inputCollector.io.readMask(0) := true.B
  val finalOutputBeat = finalBeat(outputIndex, parallelism, outFeatures)

  inputCollector.io.release := state === waitMacResult && io.out.fire && finalOutputBeat

  val weightMem = SyncReadMem(outFeatures * inFeatures, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outFeatures, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))

  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, outFeatures)
    val weightAddress = address.safeIndex * inFeatures.U + inFeature
    weightRead(lane) := weightMem.read(weightAddress, state === readParameters && address.valid).asSInt
    biasRead(lane) := biasMem.read(address.safeIndex, state === readParameters && inFeature === 0.U && address.valid).asSInt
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
    val address = laneAddress(outputIndex, lane, outFeatures)

    macArray.io.in.bits.laneValid(lane) := address.valid
    macArray.io.in.bits.x(lane) := inputCollector.io.readData(0)
    macArray.io.in.bits.y(lane) := Mux(address.valid, weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  switch(state) {
    is(loadInput) {
      when(inputCollector.io.available) {
        outputIndex := 0.U
        inFeature := 0.U
        state := readParameters
      }
    }

    is(readParameters) {
      state := Mux(inputCollector.io.readIssuedAll, accumulate, readInputs)
    }

    is(readInputs) {
      when(inputCollector.io.readIssuedAll) { state := accumulate }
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
