package generator

import model._

/** Shape and signed element format, independent of memory capacity and lane count. */
case class TensorLayout(shape: Seq[Int], bitWidth: Int) {
  require(shape.nonEmpty && shape.forall(_ > 0), s"Invalid tensor shape: $shape")
  require(bitWidth > 0)
  private val count = shape.map(BigInt(_)).product
  require(count < Int.MaxValue, s"Tensor is too large: $shape")
  val elements: Int = count.toInt
}

case class PlannedNode(node: ModelNode, input: TensorLayout, output: TensorLayout)

case class StagePlan(index: Int, nodes: Vector[PlannedNode]) {
  require(nodes.nonEmpty, "An execution stage must contain an operation")
  require(nodes.size == 1 || NodeSemantics.capability(nodes.head.node) != OperatorCapability.LayoutBoundary,
    "Shape changes retain a separate stored stage")
  nodes.tail.foreach { entry =>
    require(NodeSemantics.capability(entry.node) == OperatorCapability.Elementwise,
      "Only element-wise operators can follow a stage's first operator")
    require(entry.input.shape == entry.output.shape, "A chained operator must preserve tensor shape")
  }
  nodes.sliding(2).filter(_.size == 2).foreach { pair =>
    require(pair.head.output == pair.last.input && pair.head.node.outputTensor == pair.last.node.inputTensor,
      "Chained operators must have matching tensors and layouts")
  }
  val input: TensorLayout = nodes.head.input
  val output: TensorLayout = nodes.last.output
  val accessPattern: control.AccessPattern = NodeSemantics.accessPattern(nodes.head.node, input)
  val hasMemoryOperator: Boolean = NodeSemantics.requiresMemory(nodes.head.node)
}

case class ExecutionPlan(input: TensorLayout, output: TensorLayout, stages: Vector[StagePlan]) {
  // Internal stream layouts do not need activation-memory storage.
  val storedTensors: Seq[TensorLayout] = input +: stages.map(_.output)
  val capacity: Int =
    (storedTensors.map(_.elements) ++ stages.collect {
      case stage if stage.accessPattern.isInstanceOf[control.Window] =>
        val w = stage.accessPattern.asInstanceOf[control.Window]
        val slots = BigInt(w.outChannels) *
          math.max(w.height * w.width,
            w.outputHeight * w.outputWidth)
        require(slots < Int.MaxValue,
          "Convolution storage exceeds supported capacity")
        slots.toInt
    }).max
  val storageWidth: Int = storedTensors.map(_.bitWidth).max
}

object ExecutionPlan {
  /** Retain the original execution path for comparison and unsupported chains. */
  def chainingEnabled: Boolean = sys.props.get("nn2hl.chainOperators").forall(_.toBoolean)

  /** Greedy, deterministic grouping; no hardware or model-specific rules. */
  def group(nodes: Seq[PlannedNode], chainOperators: Boolean = true): Vector[StagePlan] = {
    var groups = Vector.empty[StagePlan]
    nodes.foreach { entry =>
      val append = chainOperators && groups.nonEmpty &&
        NodeSemantics.capability(entry.node) == OperatorCapability.Elementwise &&
        NodeSemantics.capability(groups.last.nodes.head.node) != OperatorCapability.LayoutBoundary
      if (append) groups = groups.init :+ StagePlan(groups.last.index, groups.last.nodes :+ entry)
      else groups :+= StagePlan(groups.size, Vector(entry))
    }
    groups
  }

  def inputLayout(model: QuantizedModel): TensorLayout = {
    require(model.inputs.size == 1 && model.outputs.size == 1, "Execution requires one model input and one output")
    val input = model.inputs.head
    require(input.shape.nonEmpty && input.shape.head == 1, "Execution currently supports batch size 1")
    val format = model.quantization.getOrElse(input.name, throw new IllegalArgumentException(s"Missing quantization for '${input.name}'"))
    val bits = format.dataType.toLowerCase match {
      case "int8" => 8
      case "int16" => 16
      case "int32" => 32
      case other => throw new IllegalArgumentException(s"Signed tensor storage does not support input format '$other'")
    }
    TensorLayout(input.shape.tail, bits)
  }

  def build(model: QuantizedModel, chainOperators: Boolean = chainingEnabled): ExecutionPlan = {
    val input = inputLayout(model)
    var current = input
    var tensor = model.inputs.head.name
    var nodes = Vector.empty[PlannedNode]
    val produced = scala.collection.mutable.Set(tensor)

    model.nodes.foreach { node =>
      require(node.inputTensor == tensor, s"Two-buffer execution requires a single live chain: '${node.name}' reads '${node.inputTensor}', expected '$tensor'. Branches/skips need a tensor-lifetime allocator.")
      require(!produced(node.outputTensor), s"Tensor '${node.outputTensor}' is produced more than once")
      val next = NodeSemantics.outputLayout(node, current)
      nodes :+= PlannedNode(node, current, next)
      current = next
      tensor = node.outputTensor
      produced += tensor
    }
    val output = model.outputs.head
    require(output.tensor.getOrElse(output.name) == tensor, "Model output must be the final tensor in the execution chain")
    require(output.shape.nonEmpty && output.shape.head == 1 && output.shape.tail == current.shape, "Model output shape does not match the generated execution plan")
    ExecutionPlan(input, current, group(nodes, chainOperators))
  }
}
