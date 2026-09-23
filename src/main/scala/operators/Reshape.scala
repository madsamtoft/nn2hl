package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes._

/** Changes only the logical tensor shape; row-major stream order is unchanged. */
class Reshape(parallelism: Int, dataWidth: Int) extends Module {
  require(parallelism > 0)
  require(dataWidth > 0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, dataWidth)))
    val out = Decoupled(new TensorBeat(parallelism, dataWidth))
  })

  io.out <> io.in
}
