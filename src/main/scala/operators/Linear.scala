package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import topHelper.DataTypes._
import operators.operatorHelper.MACArray
/** Computes a signed fully connected (linear) layer.
 *
 * Input:
 *   in:      [input feature]
 *   weights: [output feature][input feature]
 *   bias:    [output feature]
 *
 * Output:
 *   out:     [output feature]
 *
 * Each output is computed as:
 *
 *   out[o] = bias[o] + sum(in[i] * weights[o][i])
 *
 * Inputs and weights use the globally defined activation and weight bit widths.
 * Products are accumulated with the globally defined accumulator bit width,
 * and biases use the globally defined bias bit width.
 *
 * The output remains in the accumulator domain. Activation and requantization
 * are handled separately.
 *
 * This implementation is fully combinational and does not attempt to
 * optimize multiplier usage, hardware area, or throughput.
 */
class Linear(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(parallelism > 0)

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(inFeatures, SInt(activationBitWidth.W))))
    val out = Decoupled(Vec(outFeatures, SInt(accumulatorBitWidth.W)))
  })

  // --------------------------------------------------------------------------
  // State
  // --------------------------------------------------------------------------

  val idle :: readParameters :: accumulate :: waitMacResult :: waitOutput :: Nil = Enum(5)
  val state = RegInit(idle)

  // --------------------------------------------------------------------------
  // Counters
  // --------------------------------------------------------------------------

  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))

  // --------------------------------------------------------------------------
  // Input / output storage
  // --------------------------------------------------------------------------

  val inputReg = RegInit(0.U.asTypeOf(io.in.bits))
  val outputs = RegInit(0.U.asTypeOf(io.out.bits))

  when(io.in.fire) {
    inputReg := io.in.bits
  }

  io.out.bits := outputs
  io.in.ready := state === idle
  io.out.valid := state === waitOutput

  // --------------------------------------------------------------------------
  // Weight and bias memory
  // --------------------------------------------------------------------------

  val weightMem = SyncReadMem(outFeatures * inFeatures, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outFeatures, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))

  val biasReg = Reg(Vec(parallelism, SInt(biasBitWidth.W)))

  for (lane <- 0 until parallelism) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U
    val safeOutIndex = Mux(validLane, outIndex, 0.U)

    val weightAddress = safeOutIndex * inFeatures.U + inFeature

    weightRead(lane) := weightMem.read(weightAddress, state === readParameters && validLane).asSInt
    biasRead(lane) := biasMem.read(safeOutIndex, state === readParameters && inFeature === 0.U && validLane).asSInt
  }

  // Store biases when reading the first feature of an output group
  when(state === accumulate && inFeature === 0.U) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  // --------------------------------------------------------------------------
  // MAC array
  // --------------------------------------------------------------------------

  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult

  val firstBeat = inFeature === 0.U
  val lastBeat = inFeature === (inFeatures - 1).U

  macArray.io.in.bits.first := firstBeat
  macArray.io.in.bits.last := lastBeat

  for (lane <- 0 until parallelism) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U

    macArray.io.in.bits.laneValid(lane) := validLane
    macArray.io.in.bits.x(lane) := inputReg(inFeature)
    macArray.io.in.bits.y(lane) := Mux(validLane, weightRead(lane), 0.S)
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    is(idle) {
      when(io.in.fire) {
        outputIndex := 0.U
        inFeature := 0.U
        state := readParameters
      }
    }

    // Supply addresses to SyncReadMem.
    // Data is available during the following cycle.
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
      when(macArray.io.out.fire) {
        for (lane <- 0 until parallelism) {
          val outIndex = outputIndex +& lane.U
          val validLane = outIndex < outFeatures.U
          val safeOutIndex = Mux(validLane, outIndex, 0.U)

          when(macArray.io.out.bits.laneValid(lane)) {
            outputs(safeOutIndex) :=
              macArray.io.out.bits.data(lane) +
                biasReg(lane).pad(accumulatorBitWidth)
          }
        }

        val nextOutputIndex = outputIndex +& parallelism.U

        when(nextOutputIndex >= outFeatures.U) {
          state := waitOutput
        }.otherwise {
          outputIndex := nextOutputIndex
          inFeature := 0.U
          state := readParameters
        }
      }
    }

    is(waitOutput) {
      when(io.out.fire) {
        state := idle
      }
    }
  }
}