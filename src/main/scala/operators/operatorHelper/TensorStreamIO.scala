package operators.operatorHelper

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes.TensorBeat

class TensorStreamIO(lanes: Int, inputWidth: Int, outputWidth: Int) extends Bundle {
  require(lanes > 0)
  require(inputWidth > 0)
  require(outputWidth > 0)

  val in = Flipped(Decoupled(new TensorBeat(lanes, inputWidth)))
  val out = Decoupled(new TensorBeat(lanes, outputWidth))
}

object TensorStream {
  case class LaneAddress(index: UInt, valid: Bool, safeIndex: UInt)

  def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))

  def finalBeat(index: UInt, lanes: Int, elements: Int): Bool = index +& lanes.U >= elements.U

  def laneAddress(index: UInt, lane: Int, elements: Int): LaneAddress = {
    val elementIndex = index +& lane.U
    val valid = elementIndex < elements.U
    LaneAddress(elementIndex, valid, Mux(valid, elementIndex, 0.U))
  }

  def connectCombinational(input: DecoupledIO[TensorBeat], output: DecoupledIO[TensorBeat]): Unit = {
    input.ready := output.ready
    output.valid := input.valid
    output.bits.laneValid := input.bits.laneValid
    output.bits.last := input.bits.last
  }
}
