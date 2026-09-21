package operators

import chisel3._
import chisel3.util._
import topHelper.DataTypes._
import operators.operatorHelper.MAC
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
  val idle :: clearMac :: accumulate :: storeOutput :: waitOutput :: Nil = Enum(5)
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
  val macs = Seq.fill(macCount) { Module(new MAC(activationBitWidth, accumulatorBitWidth)) }

  for (lane <- 0 until macCount) {
    val outIndex = outputIndex +& lane.U
    val validLane = outIndex < outFeatures.U

    val safeOutIndex = Mux(validLane, outIndex, 0.U)

    val mac = macs(lane)

    mac.io.clear := state === clearMac
    mac.io.enable := state === accumulate && validLane
    mac.io.x_input := inputReg(inFeature)
    mac.io.y_input := Mux(validLane, io.weights(safeOutIndex)(inFeature), 0.S)
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    is(idle) {
      when(io.in.fire) {
        outputIndex := 0.U
        inFeature := 0.U
        state := clearMac
      }
    }

    is(clearMac) {
      inFeature := 0.U
      state := accumulate
    }

    is(accumulate) {
      when(inFeature === (inFeatures - 1).U) {
        inFeature := 0.U
        state := storeOutput
      }.otherwise {
        inFeature := inFeature + 1.U
      }
    }

    is(storeOutput) {
      for (lane <- 0 until macCount) {
        val outIndex = outputIndex +& lane.U
        val validLane = outIndex < outFeatures.U
        val safeOutIndex = Mux(validLane, outIndex, 0.U)

        when(validLane) {
          outputs(safeOutIndex) := macs(lane).io.result + io.bias(safeOutIndex).pad(accumulatorBitWidth)
        }
      }

      val nextOutputIndex = outputIndex +& macCount.U

      when(nextOutputIndex >= outFeatures.U) {
        state := waitOutput
      }.otherwise {
        outputIndex := nextOutputIndex
        state := clearMac
      }
    }

    is(waitOutput) {
      when(io.out.fire) {
        state := idle
      }
    }
  }
}