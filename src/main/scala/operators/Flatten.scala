package operators

import chisel3._

import operators.operatorHelper.TensorStreamIO
/** Changes only the logical tensor shape; row-major stream order is unchanged. */
class Flatten(parallelism: Int, dataWidth: Int) extends Module {
  require(parallelism > 0)
  require(dataWidth > 0)

  val io = IO(new TensorStreamIO(parallelism, dataWidth, dataWidth))

  io.out <> io.in
}
