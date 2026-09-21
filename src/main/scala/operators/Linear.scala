package operators

import chisel3._
import chisel3.util._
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
class Linear(inFeatures: Int, outFeatures: Int, macCount: Int = 1) extends Module {
  require(inFeatures > 0)
  require(outFeatures > 0)
  require(macCount > 0)

  private def counterWidth(size: Int): Int =
    math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(inFeatures, SInt(activationBitWidth.W))))
    val out = Decoupled(Vec(outFeatures, SInt(accumulatorBitWidth.W)))

    val weights = Input(Vec(outFeatures, Vec(inFeatures, SInt(weightBitWidth.W))))
    val bias = Input(Vec(outFeatures, SInt(biasBitWidth.W)))
  })

  // State
  val idle :: accumulate :: waitMacResult :: waitOutput :: Nil = Enum(4)
  val state = RegInit(idle)

  // Counters
  val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val inFeature = RegInit(0.U(counterWidth(inFeatures).W))

  // Input storage
  val inputReg = RegInit(0.U.asTypeOf(io.in.bits))

  when(io.in.fire) {
    inputReg := io.in.bits
  }

  // Output storage
  val outputs = RegInit(0.U.asTypeOf(io.out.bits))
  io.out.bits := outputs

  // Handshake
  io.in.ready := state === idle
  io.out.valid := state === waitOutput

  // MAC array
  val macArray = Module(new MACArray(macCount, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult

  val firstBeat = inFeature === 0.U
  val lastBeat = inFeature === (inFeatures - 1).U
  macArray.io.in.bits.first := firstBeat
  macArray.io.in.bits.last := lastBeat

  for (lane <- 0 until macCount) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U
    val safeOutIndex = Mux(validLane, outIndex, 0.U)

    macArray.io.in.bits.laneValid(lane) := validLane
    macArray.io.in.bits.x(lane) := inputReg(inFeature)
    macArray.io.in.bits.y(lane) := Mux(validLane, io.weights(safeOutIndex)(inFeature), 0.S)
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    is(idle) {
      when(io.in.fire) {
        outputIndex := 0.U
        inFeature := 0.U
        state := accumulate
      }
    }

    is(accumulate) {
      when(macArray.io.in.fire) {
        when(inFeature === (inFeatures - 1).U) {
          inFeature := 0.U
          state := waitMacResult
        }.otherwise {
          inFeature := inFeature + 1.U
        }
      }
    }

    is(waitMacResult) {
      when(macArray.io.out.fire) {
        for (lane <- 0 until macCount) {
          val outIndex = outputIndex +& lane.U
          val validLane = outIndex < outFeatures.U
          val safeOutIndex = Mux(validLane, outIndex, 0.U)
          when(macArray.io.out.bits.laneValid(lane)) {
            outputs(safeOutIndex) := macArray.io.out.bits.data(lane) +
              io.bias(safeOutIndex).pad(accumulatorBitWidth)
          }
        }

        val nextOutputIndex = outputIndex +& macCount.U
        when(nextOutputIndex >= outFeatures.U) {
          state := waitOutput
        }.otherwise {
          outputIndex := nextOutputIndex
          inFeature := 0.U
          state := accumulate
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