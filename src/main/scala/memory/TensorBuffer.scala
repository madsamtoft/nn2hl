package memory

import chisel3._
import helpers.BuildMode
import operators.operatorHelper.StreamTypes.TensorBeat
import operators.operatorHelper.TensorStreamIO

/** Inter-node FIFO; preserves all lanes, laneValid, and last without changing tensor shape. */
class TensorBuffer(elements: Int, lanes: Int, dataWidth: Int, bufferedTensors: Int = 1, useFpgaRam: Boolean = BuildMode.useFpgaRam) extends Module {
  require(elements > 0)
  require(lanes > 0)
  require(dataWidth > 0)
  require(bufferedTensors > 0)

  private val beatsPerTensor = (elements.toLong + lanes - 1L) / lanes
  private val capacity = beatsPerTensor * bufferedTensors
  require(capacity <= Int.MaxValue, "TensorBuffer capacity exceeds the supported address range")

  val io = IO(new TensorStreamIO(lanes, dataWidth, dataWidth))
  val fifo = Module(new RamFifo(new TensorBeat(lanes, dataWidth), capacity.toInt, useFpgaRam))
  fifo.io.in <> io.in
  io.out <> fifo.io.out
}
