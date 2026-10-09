package generator

import chisel3._
import config.NumericalPrecision
import interfaces._
import model.QuantizedModel

/** One arithmetic operation; shared MemoryHandler supplies inputs and accepts results. */
class ExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                     precision: NumericalPrecision) extends Module {
  val io = IO(new Bundle {
    val control = new ExecutionControl
    val in = Flipped(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    val out = new TensorStreamPort(parallelism, plan.output.bitWidth)
  })
  private val active = RegInit(false.B)
  io.control.busy := active
  io.control.done := active && io.out.fire && io.out.bits.last
  when(io.control.start) {
    assert(!active, "Cannot start a busy operation")
    active := true.B
  }
  when(io.control.done) { active := false.B }

  private val result = withReset(reset.asBool || !active) {
    val inputPort = Wire(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    inputPort.valid := io.in.valid && active
    inputPort.bits := io.in.bits
    io.in.ready := inputPort.ready && active
    val input = TraversalTensor(inputPort, plan.input.shape, plan.input.bitWidth, parallelism)
    if (plan.hasMemoryOperator) {
      NodeBuilder.buildTraversalNode(model, plan.nodes.head.node, input, parallelism, precision)
    } else {
      val port = Wire(new TensorStreamPort(parallelism, plan.input.bitWidth))
      port.valid := inputPort.valid
      inputPort.ready := port.ready
      port.bits.data := inputPort.bits.data
      port.bits.laneValid := inputPort.bits.laneValid
      port.bits.last := inputPort.bits.last
      NodeBuilder.buildStreamNode(plan.nodes.head.node,
        StreamTensor(port, plan.input.shape, plan.input.bitWidth, parallelism), parallelism, precision)
    }
  }
  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  StreamChecks.assertStable(io.out)
}
