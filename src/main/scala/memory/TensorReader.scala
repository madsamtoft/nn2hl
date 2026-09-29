package memory

import chisel3._
import chisel3.util._
import interfaces.MemoryOperatorIO
import stream.TensorStream.{counterWidth, finalBeat, laneAddress}

/** Reads a stored tensor in row-major order and holds each beat under backpressure. */
class TensorReader(elements: Int, parallelism: Int, dataWidth: Int) extends Module {
  require(elements > 0 && parallelism > 0 && dataWidth > 0)
  val io = IO(new MemoryOperatorIO(parallelism, elements, dataWidth, dataWidth))
  private val read :: capture :: emit :: Nil = Enum(3)
  private val state = RegInit(read)
  private val index = RegInit(0.U(counterWidth(elements).W))
  private val saved = Reg(chiselTypeOf(io.out.bits))
  io.in.request := state === read
  io.in.release := io.out.fire && io.out.bits.last
  io.out.valid := state === emit
  io.out.bits := saved
  for (lane <- 0 until parallelism) {
    val address = laneAddress(index, lane, elements)
    io.in.address(lane) := address.safeIndex
    io.in.enable(lane) := address.valid
  }
  switch(state) {
    is(read) { when(io.in.fire) { state := capture } }
    is(capture) {
      assert(io.in.dataValid, "TensorReader requires the one-cycle memory response")
      saved.data := io.in.data
      saved.laneValid := io.in.enable
      saved.last := finalBeat(index, parallelism, elements)
      state := emit
    }
    is(emit) {
      when(io.out.fire) {
        index := Mux(saved.last, 0.U, index + parallelism.U)
        state := read
      }
    }
  }
}
