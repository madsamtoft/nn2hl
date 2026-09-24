package operators.operatorHelper

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes.TensorBeat
import operators.operatorHelper.TensorStream._

class TensorCollector(numElements: Int, lanes: Int, dataWidth: Int) extends Module {
  require(numElements > 0)
  require(lanes > 0)
  require(dataWidth > 0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(lanes, dataWidth)))
    val data = Output(Vec(numElements, SInt(dataWidth.W)))
    val complete = Output(Bool())
    val full = Output(Bool())
    val release = Input(Bool())
  })

  val buffer = Reg(Vec(numElements, SInt(dataWidth.W)))
  val index = RegInit(0.U(counterWidth(numElements).W))
  val full = RegInit(false.B)

  val isFinalBeat = finalBeat(index, lanes, numElements)

  // release has priority below, so do not acknowledge an input on that cycle.
  io.in.ready := !full && !io.release
  io.data := buffer
  io.full := full
  io.complete := io.in.fire && isFinalBeat

  when(io.release) {
    index := 0.U
    full := false.B
  }.elsewhen(io.in.fire) {
    assert(io.in.bits.last === isFinalBeat, "TensorBeat.last does not match the tensor size")

    for (lane <- 0 until lanes) {
      val address = laneAddress(index, lane, numElements)

      assert(io.in.bits.laneValid(lane) === address.valid, "TensorBeat.laneValid does not match the tensor size")

      when(address.valid) {
        buffer(address.safeIndex) := io.in.bits.data(lane)
      }
    }

    when(isFinalBeat) {
      index := 0.U
      full := true.B
    }.otherwise {
      index := index + lanes.U
    }
  }
}
