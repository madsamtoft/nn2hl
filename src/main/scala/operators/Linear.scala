package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import memory.TensorMemoryReadIO
import stream.TensorStream.{counterWidth, finalBeat, laneAddress}
import operators.common.MACArray
import stream.TensorTransfer
import config.HardwareConfig._
/** Sequential fully connected layer using an external TensorMemory.
 *
 * Each output lane computes one output feature. All lanes read the same input
 * feature while using independent weights.
 *
 * TensorMemory has a fixed one-cycle read latency.
 */
class Linear(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(parallelism > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val io = IO(new Bundle {
    val in = new TensorMemoryReadIO(parallelism, inFeatures, activationBitWidth)
    val out = Decoupled(new TensorTransfer(parallelism, accumulatorBitWidth))
  })

  val readOperands :: accumulate :: waitMacResult :: Nil = Enum(3)
  val state = RegInit(readOperands)

  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))
  val finalOutputBeat = finalBeat(outputIndex, parallelism, outFeatures)

  val firstAcc = inFeature === 0.U

  val lastAcc = inFeature === (inFeatures - 1).U

  // Keep requesting the current input feature until TensorMemory says that it has already been written.
  io.in.request := state === readOperands

  val readFire = io.in.request && io.in.ready

  // Release the input tensor after the final output beat has been consumed.
  io.in.release := (state === waitMacResult) && io.out.fire && finalOutputBeat

  // Parameter memories.
  val weightMem = SyncReadMem(outFeatures * inFeatures, UInt(weightBitWidth.W))

  val biasMem = SyncReadMem(outFeatures, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)

  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))

  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))
  val laneValid = Wire(Vec(parallelism, Bool()))

  // All output lanes use the same input feature, but each lane corresponds to a different output feature and therefore has a different weight.
  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, outFeatures)
    laneValid(lane) := address.valid

    /* Every active lane requests the same scalar input feature.
     * TensorMemory handles conversion from this logical element address to
     * the physical RAM word and element offset.
     */
    io.in.address(lane) := inFeature
    io.in.enable(lane) := address.valid
    val weightAddress = address.safeIndex * inFeatures.U + inFeature
    weightRead(lane) := weightMem.read(weightAddress, readFire && address.valid).asSInt
    biasRead(lane) := biasMem.read(address.safeIndex, readFire && firstAcc && address.valid).asSInt
  }

  // Bias arrives one cycle after the first read request.
  when(state === accumulate && firstAcc) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  // MAC array
  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))

  // TensorMemory, weightMem and biasMem all have one-cycle read latency.
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := (state === waitMacResult) && io.out.ready
  macArray.io.in.bits.first := firstAcc
  macArray.io.in.bits.last := lastAcc

  for (lane <- 0 until parallelism) {
    macArray.io.in.bits.laneValid(lane) := laneValid(lane)
    macArray.io.in.bits.x(lane) := io.in.data(lane)
    macArray.io.in.bits.y(lane) := Mux(laneValid(lane), weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := (state === waitMacResult) && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  // Controller
  switch(state) {
    // Hold inFeature until the corresponding tensor element exists
    is(readOperands) {
      when(readFire) {
        state := accumulate
      }
    }

    // Consume the input feature and corresponding weights
    is(accumulate) {
      when(macArray.io.in.fire) {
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
}