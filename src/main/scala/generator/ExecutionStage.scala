package generator

import chisel3._
import config.{MemoryPipelining, NumericalPrecision}
import interfaces._
import model.{AddNode, QuantizedModel}
import stream.TensorStream

object ExecutionStage {
  def addOperandPipelinePlan(plan: StagePlan, instances: Int, enable: Boolean): Option[MemoryPipelining.AddOperandPlan] =
    plan.head.node match {
      case node: AddNode => Some(MemoryPipelining.addOperandPlan(enable, instances, node.input1.bits, node.input2.bits))
      case _ => None
    }

  def resultPipelinePlan(plan: StagePlan, instances: Int, enable: Boolean): MemoryPipelining.StageResultPlan =
    MemoryPipelining.StageResultPlan(plan.index, instances,
      plan.streamNodes.zipWithIndex.collect { case (entry, index) if entry.node.isInstanceOf[model.RequantizeNode] =>
        index -> MemoryPipelining.resultPlan(enable, instances, entry.output.bitWidth)
      })
}

/** One memory-to-memory stage, with direct streams between its operators. */
class ExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                     precision: NumericalPrecision, linearLane: Option[LinearLane] = None,
                     externalConv: Boolean = false, resultInstances: Int = 1,
                     pipelining: Boolean = MemoryPipelining.enabled, sharedMac: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val control = new ExecutionControl
    val in = Flipped(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    val out = new TensorStreamPort(parallelism, plan.output.bitWidth)
  })
  val shared = if (sharedMac) Some(IO(new SharedMacPort)) else None
  val convParameters = if (externalConv) Some(IO(Input(new ScalarParameterResponse(
    config.HardwareConfig.weightBitWidth, config.HardwareConfig.biasBitWidth)))) else None
  val skipData = plan.head.node match {
    case n: AddNode => Some(IO(Input(SInt(n.input2.bits.W))))
    case _ => None
  }
  private val active = RegInit(false.B)
  io.control.busy := active
  io.control.done := active && io.out.fire && io.out.bits.last
  when(io.control.start) {
    assert(!active, "Cannot start a busy stage")
    active := true.B
  }
  when(io.control.done) { active := false.B }

  private val result = withReset(reset.asBool || !active) {
    val selected = ExecutionStage.resultPipelinePlan(plan, resultInstances, pipelining).nodes.toMap
    def deliver(stream: StreamTensor, index: Int): StreamTensor = {
      if (selected.get(index).exists(_.registered)) {
        StreamChecks.assertStable(stream.port)
        stream.copy(port = TensorStream.registered(stream.port, stream.lanes, stream.bitWidth))
      } else stream
    }
    val inputPort = Wire(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    inputPort.valid := io.in.valid && active
    inputPort.bits := io.in.bits
    io.in.ready := inputPort.ready && active
    val input = TraversalTensor(inputPort, plan.head.input.shape, plan.input.bitWidth, parallelism)
    val first = if (skipData.isDefined) {
      require(parallelism == 1, "Residual Add is supported only at P=1")
      val node = plan.head.node.asInstanceOf[AddNode]
      val add = Module(new operators.QuantizedAdd(node, precision.requantizeFractionalBits,
        pipelineOperands = ExecutionStage.addOperandPipelinePlan(plan, resultInstances, pipelining).get.registered))
      add.skip := skipData.get
      add.io.in.valid := inputPort.valid
      inputPort.ready := add.io.in.ready
      add.io.in.bits.data := inputPort.bits.data
      add.io.in.bits.laneValid := inputPort.bits.laneValid
      add.io.in.bits.last := inputPort.bits.last
      StreamTensor(add.io.out, node.outputShape, node.output.bits, 1)
    } else if (plan.hasMemoryOperator) {
      NodeBuilder.buildTraversalNode(model, plan.head.node, input, parallelism, precision, linearLane, convParameters,
        pipelineConvParameters = pipelining && externalConv, sharedMac = shared)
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
    plan.streamNodes.tail.zipWithIndex.foldLeft(deliver(first, 0)) { case (stream, (entry, index)) =>
      require(stream.shape == entry.input.shape && stream.bitWidth == entry.input.bitWidth,
        "Chained stream must match its planned tensor layout")
      StreamChecks.assertStable(stream.port)
      deliver(NodeBuilder.buildStreamNode(entry.node, stream, parallelism, precision), index + 1)
    }
  }
  require(result.shape == plan.output.shape && result.bitWidth == plan.output.bitWidth)
  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  StreamChecks.assertStable(io.out)
}
