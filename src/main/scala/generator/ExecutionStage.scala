package generator

import chisel3._
import interfaces._
import model.QuantizedModel
import stream.StreamQueue

/** One traversal-fed operator (or a sequential stream), followed by registered stream operators. */
class ExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int) extends Module {
  val io = IO(new ExecutionStageIO(parallelism, plan.input.elements, plan.input.bitWidth, plan.output.bitWidth))
  private val active = RegInit(false.B)
  private val coreFinished = RegInit(false.B)
  io.control.busy := active
  io.control.done := active && io.out.fire && io.out.bits.last
  when(io.control.start) {
    assert(!active, "Cannot start a busy execution stage")
    active := true.B
    coreFinished := false.B
  }
  when(io.control.done) { active := false.B }

  // Existing operator FSMs remain independently usable. Inactive stages are reset.
  private val result = withReset(reset.asBool || !active) {
    val traversalPort = Wire(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    traversalPort.valid := io.in.valid && active && !coreFinished
    traversalPort.bits := io.in.bits
    io.in.ready := traversalPort.ready && active && !coreFinished
    val input = TraversalTensor(traversalPort, plan.input.shape, plan.input.bitWidth, parallelism)

    def registered(input: StreamTensor): StreamTensor = {
      // Two entries, no flow/pipe bypass: both data and reverse-ready paths stop here.
      val boundary = Module(new StreamQueue(new TensorBeat(parallelism, input.bitWidth), 2))
      boundary.io.enq <> input.port
      val output = Wire(new TensorStreamPort(parallelism, input.bitWidth))
      output.bits := boundary.io.deq.bits
      output.valid := boundary.io.deq.valid
      boundary.io.deq.ready := output.ready
      StreamTensor(output, input.shape, input.bitWidth, parallelism)
    }

    val core = if (plan.hasMemoryOperator) {
      NodeBuilder.buildTraversalNode(model, plan.nodes.head.node, input, parallelism)
    } else {
      val port = Wire(new TensorStreamPort(parallelism, plan.input.bitWidth))
      port.valid := traversalPort.valid
      traversalPort.ready := port.ready
      port.bits.data := traversalPort.bits.data
      port.bits.laneValid := traversalPort.bits.laneValid
      port.bits.last := traversalPort.bits.last
      StreamTensor(port, plan.input.shape, plan.input.bitWidth, parallelism)
    }
    when(active && core.port.fire && core.port.bits.last) { coreFinished := true.B }
    var stream = registered(core)
    val lightweight = if (plan.hasMemoryOperator) plan.nodes.tail else plan.nodes
    lightweight.foreach { entry =>
      val output = NodeBuilder.buildStreamNode(entry.node, stream, parallelism)
      stream = if (NodeBuilder.changesOnlyShape(entry.node)) output else registered(output)
      require(stream.shape == entry.output.shape && stream.bitWidth == entry.output.bitWidth, s"${entry.node.name}: generated stream differs from execution plan")
    }
    stream
  }

  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  StreamChecks.assertStable(io.out)
}
