package operators

import chisel3._
import interfaces.TensorStreamIO

/** Changes only the logical tensor shape; row-major stream order is unchanged. */
class Flatten(dataWidth: Int) extends Module {
  require(dataWidth > 0)

  val io = IO(new TensorStreamIO(1, dataWidth, dataWidth))

  io.out <> io.in
}
