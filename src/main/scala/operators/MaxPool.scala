package operators

import chisel3._
import interfaces.{TraversalOperatorIO, StreamChecks}
import operators.common.QuantizedMath

class MaxPool(parallelism: Int, bitWidth: Int) extends Module {
  require(parallelism > 0 && bitWidth > 0)

  val io = IO(new TraversalOperatorIO(parallelism, bitWidth, bitWidth))

  private val minimum = QuantizedMath.signedMinimum(bitWidth)
  private val emitting = RegInit(false.B)
  private val maxima =
    RegInit(VecInit(Seq.fill(parallelism)(minimum.S(bitWidth.W))))
  private val laneValid = Reg(chiselTypeOf(io.out.bits.laneValid))
  private val last = RegInit(false.B)

  io.in.ready := !emitting
  io.out.valid := emitting
  io.out.bits.data := maxima
  io.out.bits.laneValid := laneValid
  io.out.bits.last := last

  when(io.in.fire) {
    for (lane <- 0 until parallelism) {
      val previous =
        Mux(io.in.bits.first, minimum.S(bitWidth.W), maxima(lane))
      val value = io.in.bits.data(lane)

      maxima(lane) := Mux(
        io.in.bits.laneValid(lane) && value > previous,
        value,
        previous
      )
    }

    when(io.in.bits.endGroup) {
      laneValid := io.in.bits.laneValid
      last := io.in.bits.last
      emitting := true.B
    }
  }

  when(io.out.fire) {
    emitting := false.B
  }

  StreamChecks.assertStable(io.out)
}