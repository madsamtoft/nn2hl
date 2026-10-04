package control

import chisel3._
import stream.TensorStream.counterWidth

/** Internal descriptor: activation addresses never leave PipelineControl for an operator. */
class TraversalRequest(parallelism: Int, capacity: Int, dataWidth: Int) extends Bundle {
  val address = Vec(parallelism, UInt(counterWidth(capacity).W))
  val enable = Vec(parallelism, Bool())
  val laneValid = Vec(parallelism, Bool())
  val first = Bool()
  val endGroup = Bool()
  val last = Bool()
  val paddingValue = SInt(dataWidth.W)
}

class TraversalIO(parallelism: Int, capacity: Int, dataWidth: Int) extends Bundle {
  val start = Input(Bool())
  // PipelineControl pulses this once when the registered memory request fires.
  // Accepted-request metadata is captured separately before these counters advance.
  val advance = Input(Bool())
  val request = Output(new TraversalRequest(parallelism, capacity, dataWidth))
}

private[control] object TraversalMath {
  /** Constant addition in the register's width, including negative corrections.
    * Padding addresses may wrap internally; only valid coordinates are enabled.
    * Scala BigInt arithmetic here is elaboration-time arithmetic, not wide RTL.
    */
  def addConstant(value: UInt, delta: BigInt): UInt = {
    val width = value.getWidth
    val modulus = BigInt(1) << width
    val increment = ((delta % modulus) + modulus) % modulus
    if (increment == 0) value else value + increment.U(width.W)
  }

  def beats(elements: Int, lanes: Int): Int = ((elements.toLong + lanes - 1) / lanes).toInt
}

/** Static pattern dispatch. Only the matching engine is instantiated in each wrapper. */
class TensorTraversal(pattern: AccessPattern, parallelism: Int, capacity: Int, dataWidth: Int) extends Module {
  require(parallelism > 0 && capacity > 0 && dataWidth > 0 && pattern.elements <= capacity)
  val io = IO(new TraversalIO(parallelism, capacity, dataWidth))
  pattern match {
    case p: Sequential =>
      val engine = Module(new SequentialTraversal(p, parallelism, capacity, dataWidth))
      io <> engine.io
    case p: Window =>
      val engine = Module(new WindowTraversal(p, parallelism, capacity, dataWidth))
      io <> engine.io
  }
}
