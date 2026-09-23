package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.operatorHelper.MACArray
import operators.operatorHelper.StreamTypes._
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

  val inputIndex = RegInit(0.U(counterWidth(inFeatures).W))
  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  val inputReg = RegInit(VecInit(Seq.fill(inFeatures)(0.S(activationBitWidth.W))))

  io.in.ready := state === loadInput

  val finalInputBeat = inputIndex +& parallelism.U >= inFeatures.U

  when(io.in.fire) {
    assert(io.in.bits.last === finalInputBeat, "TensorBeat.last does not match the Linear input shape")

    for (lane <- 0 until parallelism) {
      val featureIndex = inputIndex +& lane.U
      val validLane = featureIndex < inFeatures.U
      assert(io.in.bits.laneValid(lane) === validLane, "TensorBeat.laneValid does not match the Linear input shape")
      when(validLane) {
        inputReg(featureIndex) := io.in.bits.data(lane)
      }
    }

    when(finalInputBeat) {
      inputIndex := 0.U
      outputIndex := 0.U
      inFeature := 0.U
      state := readParameters
    }.otherwise {
      inputIndex := inputIndex + parallelism.U
    }
  }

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
    macArray.io.in.bits.x(lane) := inputReg(inFeature)
    macArray.io.in.bits.y(lane) := Mux(validLane, weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := outputIndex +& parallelism.U >= outFeatures.U

  switch(state) {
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
        val nextOutputIndex = outputIndex +& parallelism.U

        when(nextOutputIndex >= outFeatures.U) {
          state := loadInput
        }.otherwise {
          outputIndex := nextOutputIndex
          inFeature := 0.U
          state := readParameters
        }
      }
    }
  }
}