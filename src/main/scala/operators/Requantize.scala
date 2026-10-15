package operators

import chisel3._

import config.NumericalPrecision
import operators.common.RequantizeLane
import interfaces.TensorStreamIO

/** Requantization with an elastic input register ahead of the DSP arithmetic. */
class Requantize(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int,
                 fractionalBits: Int = NumericalPrecision.Default.requantizeFractionalBits,
                 inputZeroPoint: Int = 0) extends Module {
  require(inputWidth > 0)
  require(outputWidth > 0)
  require(scale > 0.0)

  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

  val lane = Module(new RequantizeLane(inputWidth, outputWidth, scale, outputZeroPoint, fractionalBits, inputZeroPoint))

  // TensorMemory's SyncReadMem response is registered by the BRAM, but it used
  // to feed the multiplier in the same cycle.  This elastic register makes the
  // memory-to-arithmetic boundary explicit while retaining one input per cycle.
  val inputValidReg = RegInit(false.B)
  val inputDataReg = Reg(SInt(inputWidth.W))
  val inputLaneValidReg = RegInit(false.B)
  val inputLastReg = RegInit(false.B)

  val inputReady = !inputValidReg || lane.io.in.ready
  io.in.ready := inputReady
  io.out.valid := lane.io.out.valid

  lane.io.in.bits := inputDataReg
  lane.io.in.valid := inputValidReg
  lane.io.out.ready := io.out.ready

  when(inputReady) {
    inputValidReg := io.in.valid
    when(io.in.valid) {
      inputDataReg := io.in.bits.data(0)
      inputLaneValidReg := io.in.bits.laneValid(0)
      inputLastReg := io.in.bits.last
    }
  }

  // Advance tensor metadata exactly when the buffered payload enters the lane.
  // The lane's output register and these registers therefore hold one beat in
  // lockstep under downstream backpressure.
  val outputLaneValidReg = RegInit(false.B)
  val outputLastReg = RegInit(false.B)
  when(lane.io.in.ready) {
    outputLaneValidReg := inputLaneValidReg
    outputLastReg := inputLastReg
  }

  io.out.bits.data(0) := lane.io.out.bits
  io.out.bits.laneValid(0) := outputLaneValidReg
  io.out.bits.last := outputLastReg
}
