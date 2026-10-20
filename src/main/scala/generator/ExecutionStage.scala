package generator

import chisel3._
import config.NumericalPrecision
import interfaces._
import model.QuantizedModel

/** One memory-to-memory stage, with direct streams between its operators. */
class ExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                     precision: NumericalPrecision, linearLane: Option[LinearLane] = None,
                     externalConv: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val control = new ExecutionControl
    val in = Flipped(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    val out = new TensorStreamPort(parallelism, plan.output.bitWidth)
  })
  val convParameters = if (externalConv) Some(IO(Input(new ScalarParameterResponse(
    config.HardwareConfig.weightBitWidth, config.HardwareConfig.biasBitWidth)))) else None
  private val active = RegInit(false.B)
  io.control.busy := active
  io.control.done := active && io.out.fire && io.out.bits.last
  when(io.control.start) {
    assert(!active, "Cannot start a busy stage")
    active := true.B
  }
  when(io.control.done) { active := false.B }

  private val result = withReset(reset.asBool || !active) {
    val inputPort = Wire(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    inputPort.valid := io.in.valid && active
    inputPort.bits := io.in.bits
    io.in.ready := inputPort.ready && active
    val input = TraversalTensor(inputPort, plan.head.input.shape, plan.input.bitWidth, parallelism)
    val first = if (plan.hasMemoryOperator) {
      NodeBuilder.buildTraversalNode(model, plan.head.node, input, parallelism, precision, linearLane, convParameters)
    } else {
      val port = Wire(new TensorStreamPort(parallelism, plan.input.bitWidth))
      port.valid := inputPort.valid
      inputPort.ready := port.ready
      port.bits.data := inputPort.bits.data
      port.bits.laneValid := inputPort.bits.laneValid
      port.bits.last := inputPort.bits.last
      NodeBuilder.buildStreamNode(plan.head.node,
        StreamTensor(port, plan.head.input.shape, plan.input.bitWidth, parallelism), parallelism, precision)
    }
    plan.streamNodes.tail.foldLeft(first) { (stream, entry) =>
      require(stream.shape == entry.input.shape && stream.bitWidth == entry.input.bitWidth,
        "Chained stream must match its planned tensor layout")
      StreamChecks.assertStable(stream.port)
      NodeBuilder.buildStreamNode(entry.node, stream, parallelism, precision)
    }
  }
  require(result.shape == plan.output.shape && result.bitWidth == plan.output.bitWidth)
  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  StreamChecks.assertStable(io.out)
}
