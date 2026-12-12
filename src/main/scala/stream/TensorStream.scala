package stream

import chisel3._
import chisel3.util._
import interfaces.TensorStreamPort

object TensorStream {
  /** One elastic packet, without combinational forward bypass. Drain and refill
    * may coincide, preserving one packet/cycle after the extra initial cycle.
    * The caller's reset scope cancels the complete transaction atomically.
    */
  def registered(input: TensorStreamPort, lanes: Int, width: Int): TensorStreamPort = {
    val output = Wire(new TensorStreamPort(lanes, width))
    val requantizeOutputValid = RegInit(false.B)
    val requantizeOutputBits = Reg(chiselTypeOf(input.bits))
    val advance = !requantizeOutputValid || output.ready
    input.ready := advance && !Module.reset.asBool
    when(advance) {
      requantizeOutputValid := input.valid
      when(input.valid) { requantizeOutputBits := input.bits }
    }
    output.valid := requantizeOutputValid && !Module.reset.asBool
    output.bits := requantizeOutputBits
    output
  }
  /** Fall through while empty. The first stalled packet consumes the spare
    * slot, so upstream ready depends only on registered occupancy. */
  def skid(input: TensorStreamPort): TensorStreamPort = {
    val output = Wire(chiselTypeOf(input))
    val full = RegInit(false.B)
    val held = Reg(chiselTypeOf(input.bits))
    input.ready := !full && !Module.reset.asBool
    output.valid := (full || input.valid) && !Module.reset.asBool
    output.bits := Mux(full, held, input.bits)
    when(input.fire && !output.ready) {
      full := true.B
      held := input.bits
    }.elsewhen(output.ready) { full := false.B }
    output
  }

  case class LaneAddress(index: UInt, valid: Bool, safeIndex: UInt)

  def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))

  def finalPacket(index: UInt, lanes: Int, elements: Int): Bool = index +& lanes.U >= elements.U

  def laneAddress(index: UInt, lane: Int, elements: Int): LaneAddress = {
    val elementIndex = index +& lane.U
    val valid = elementIndex < elements.U
    LaneAddress(elementIndex, valid, Mux(valid, elementIndex, 0.U))
  }

  def connectCombinational(input: TensorStreamPort, output: TensorStreamPort): Unit = {
    input.ready := output.ready
    output.valid := input.valid
    output.bits.data := input.bits.data
    output.bits.laneValid := input.bits.laneValid
    output.bits.last := input.bits.last
  }
}
