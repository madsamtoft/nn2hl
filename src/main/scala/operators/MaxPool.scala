package operators

import chisel3._
import interfaces.{TraversalOperatorIO, StreamChecks}
import operators.common.QuantizedMath

/** Reduces one traversal group to its maximum. */
class MaxPool(bitWidth: Int) extends Module {
  require(bitWidth > 0)

  val io = IO(new TraversalOperatorIO(1, bitWidth, bitWidth))

  private val minimum     = QuantizedMath.signedMinimum(bitWidth)
  private val emitting    = RegInit(false.B)
  private val maximum     = RegInit(minimum.S(bitWidth.W))
  private val resultValid = RegInit(false.B)
  private val last        = RegInit(false.B)

  io.in.ready              := !emitting
  io.out.valid             := emitting
  io.out.bits.data(0)      := maximum
  io.out.bits.laneValid(0) := resultValid
  io.out.bits.last         := last

  when(io.in.fire) {
    val previous = Mux(io.in.bits.first, minimum.S(bitWidth.W), maximum)
    val value = io.in.bits.data(0)
    maximum := Mux(io.in.bits.laneValid(0) && value > previous, value, previous)

    when(io.in.bits.endGroup) {
      resultValid := io.in.bits.laneValid(0)
      last := io.in.bits.last
      emitting := true.B
    }
  }

  when(io.out.fire) {
    emitting := false.B
  }

  StreamChecks.assertStable(io.out)
}
