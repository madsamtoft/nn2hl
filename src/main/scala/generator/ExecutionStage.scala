package generator

import chisel3._
import interfaces._
import memory.TensorReader
import model.QuantizedModel
import stream.StreamQueue

/** One memory operator (or a sequential reader), followed by registered stream operators. */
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
    val memoryPort = Wire(Flipped(new TensorReadPort(parallelism, plan.input.elements, plan.input.bitWidth)))
    memoryPort.ready := io.in.ready && active && !coreFinished
    memoryPort.data := io.in.data
    memoryPort.dataValid := io.in.dataValid && active
    io.in.request := memoryPort.request && active && !coreFinished
    io.in.address := memoryPort.address
    io.in.enable := memoryPort.enable
    io.in.release := memoryPort.release && active
    val input = MemoryTensor(memoryPort, plan.input.shape, plan.input.bitWidth, parallelism)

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
      NodeBuilder.buildMemoryNode(model, plan.nodes.head.node, input, parallelism)
    } else {
      val reader = Module(new TensorReader(plan.input.elements, parallelism, plan.input.bitWidth))
      reader.io.in <> memoryPort
      StreamTensor(reader.io.out, plan.input.shape, plan.input.bitWidth, parallelism)
    }
    when(active && core.port.fire && core.port.bits.last) { coreFinished := true.B }
    var stream = registered(core)
    val lightweight = if (plan.hasMemoryOperator) plan.nodes.tail else plan.nodes
    lightweight.foreach { entry =>
      stream = registered(NodeBuilder.buildStreamNode(entry.node, stream, parallelism))
      require(stream.shape == entry.output.shape && stream.bitWidth == entry.output.bitWidth, s"${entry.node.name}: generated stream differs from execution plan")
    }
    stream
  }

  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  StreamChecks.assertStable(io.out)
}
