package stream

import chisel3._
import chisel3.util._
import interfaces.TensorStreamPort

object TensorStream {
  case class LaneAddress(index: UInt, valid: Bool, safeIndex: UInt)

  def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))

  def finalBeat(index: UInt, lanes: Int, elements: Int): Bool = index +& lanes.U >= elements.U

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
