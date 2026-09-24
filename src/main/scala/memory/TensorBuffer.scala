package memory

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes.TensorBeat
import operators.operatorHelper.TensorStreamIO

class TensorBuffer(elements: Int, lanes: Int, dataWidth: Int, bufferedTensors: Int = 1) extends Module {
  require(elements > 0)
  require(lanes > 0)
  require(dataWidth > 0)
  require(bufferedTensors > 0)

  private val beatsPerTensor = (elements + lanes - 1) / lanes
  private val depth = beatsPerTensor * bufferedTensors

  val io = IO(new TensorStreamIO(lanes, dataWidth, dataWidth))

  val memory = Module(new Queue(
    gen = new TensorBeat(lanes, dataWidth),
    entries = depth,
    pipe = true,
    flow = false,
    useSyncReadMem = (depth >= 32)
  ))

  memory.io.enq <> io.in
  io.out <> memory.io.deq
}