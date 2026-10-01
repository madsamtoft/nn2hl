package control

import chisel3._
import chisel3.util._
import stream.TensorStream.{counterWidth, finalBeat}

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

/** Counters advance only after the buffered stream beat is consumed. */
class TensorTraversal(pattern: AccessPattern, parallelism: Int, capacity: Int, dataWidth: Int) extends Module {
  require(pattern.elements <= capacity)
  val io = IO(new Bundle {
    val start = Input(Bool())
    val advance = Input(Bool())
    val request = Output(new TraversalRequest(parallelism, capacity, dataWidth))
  })
  io.request := 0.U.asTypeOf(io.request)

  pattern match {
    case p: Sequential =>
      val index = RegInit(0.U(counterWidth(p.elements).W))
      val group = RegInit(0.U(counterWidth(p.groups).W))
      val pass = RegInit(0.U(counterWidth(p.passes).W))
      val output = RegInit(0.U(counterWidth(p.broadcastOutputs.getOrElse(1)).W))
      val flat = if (p.finalFlatPass) pass === (p.passes - 1).U else false.B
      val broadcast = p.broadcastOutputs.nonEmpty
      val end = if (broadcast) index === (p.elements - 1).U else Mux(flat, finalBeat(index, parallelism, p.elements), finalBeat(index, parallelism, p.axisSize))
      val finalGroup = if (broadcast) finalBeat(output, parallelism, p.broadcastOutputs.get) else flat || group === (p.groups - 1).U
      io.request.first := index === 0.U
      io.request.endGroup := end
      io.request.last := end && finalGroup && pass === (p.passes - 1).U
      for (lane <- 0 until parallelism) {
        val element = if (broadcast) index else index +& lane.U
        val valid = if (broadcast) output +& lane.U < p.broadcastOutputs.get.U else Mux(flat, element < p.elements.U, element < p.axisSize.U)
        val groupedAddress = ((group / p.innerSize.U) * p.axisSize.U + element) * p.innerSize.U + group % p.innerSize.U
        val address = if (broadcast) element else Mux(flat, element, groupedAddress)
        io.request.address(lane) := Mux(valid, address, 0.U)
        io.request.enable(lane) := valid
        io.request.laneValid(lane) := valid
      }
      when(io.advance) {
        when(end) {
          index := 0.U
          if (broadcast) { output := Mux(finalGroup, 0.U, output + parallelism.U) }
          else {
            group := Mux(finalGroup, 0.U, group + 1.U)
            when(finalGroup) { pass := Mux(pass === (p.passes - 1).U, 0.U, pass + 1.U) }
          }
        }.otherwise { index := index + (if (broadcast) 1 else parallelism).U }
      }
      when(io.start) { index := 0.U; group := 0.U; pass := 0.U; output := 0.U }

    case p: Window =>
      require(p.paddingValue >= -(BigInt(1) << (dataWidth - 1)) && p.paddingValue < (BigInt(1) << (dataWidth - 1)))
      val output = RegInit(0.U(counterWidth(p.outputs).W))
      val tap = RegInit(0.U(counterWidth(p.taps).W))
      val end = tap === (p.taps - 1).U
      val finalOutput = finalBeat(output, parallelism, p.outputs)
      val kernelTap = tap % p.kernel.product.U
      val ky = kernelTap / p.kernel(1).U
      val kx = kernelTap % p.kernel(1).U
      io.request.first := tap === 0.U
      io.request.endGroup := end
      io.request.last := end && finalOutput
      io.request.paddingValue := p.paddingValue.S(dataWidth.W)
      for (lane <- 0 until parallelism) {
        val index = output +& lane.U
        val valid = index < p.outputs.U
        val spatial = index % (p.outputHeight * p.outputWidth).U
        val channel = if (p.reduceChannels) tap / p.kernel.product.U else index / (p.outputHeight * p.outputWidth).U
        val y = (spatial / p.outputWidth.U) * p.strides(0).U +& ky * p.dilations(0).U
        val x = (spatial % p.outputWidth.U) * p.strides(1).U +& kx * p.dilations(1).U
        val inside = valid && y >= p.pads(0).U && y < (p.shape(1) + p.pads(0)).U && x >= p.pads(1).U && x < (p.shape(2) + p.pads(1)).U
        val address = (channel * p.shape(1).U + (y - p.pads(0).U)) * p.shape(2).U + (x - p.pads(1).U)
        io.request.address(lane) := Mux(inside, address, 0.U)
        io.request.enable(lane) := inside
        io.request.laneValid(lane) := valid
      }
      when(io.advance) {
        when(end) { tap := 0.U; output := Mux(finalOutput, 0.U, output + parallelism.U) }
          .otherwise { tap := tap + 1.U }
      }
      when(io.start) { output := 0.U; tap := 0.U }
  }
}
