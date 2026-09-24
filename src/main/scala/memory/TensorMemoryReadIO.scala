package memory

import chisel3._
import chisel3.util._

class TensorMemoryReadIO(parallelism: Int, elements: Int, dataWidth: Int) extends Bundle {
  require(parallelism > 0)
  require(elements > 0)
  require(dataWidth > 0)

  private val addressWidth = math.max(1, log2Ceil(elements))

  val request = Output(Bool())
  val address = Output(Vec(parallelism, UInt(addressWidth.W)))
  val enable = Output(Vec(parallelism, Bool()))

  val ready = Input(Bool())
  val data = Input(Vec(parallelism, SInt(dataWidth.W)))

  val release = Output(Bool())
}