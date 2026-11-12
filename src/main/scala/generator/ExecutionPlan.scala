package generator

import model._
import control.StorageLayout

/** Shape and signed element format, independent of memory capacity and lane count. */
case class TensorLayout(shape: Seq[Int], bitWidth: Int) {
  require(shape.nonEmpty && shape.forall(_ > 0), s"Invalid tensor shape: $shape")
  require(bitWidth > 0)
  private val count = shape.map(BigInt(_)).product
  require(count < Int.MaxValue, s"Tensor is too large: $shape")
  val elements: Int = count.toInt
}

case class PlannedNode(node: ModelNode, input: TensorLayout, output: TensorLayout)

case class StagePlan(index: Int, nodes: Vector[PlannedNode], inputStorage: StorageLayout = StorageLayout.Packed,
                     saveToSkip: Boolean = false, readSkip: Boolean = false) {
  require(nodes.nonEmpty, "An execution stage must contain an operation")
  nodes.filter(n => NodeBuilder.changesOnlyShape(n.node)).foreach { entry =>
    require(entry.input.elements == entry.output.elements && entry.input.bitWidth == entry.output.bitWidth,
      "A view must preserve element count and integer format")
  }
  // Leading views describe the loaded input; they have no stream hardware.
  private val firstOperation = nodes.indexWhere(n => !NodeBuilder.changesOnlyShape(n.node))
  val streamNodes: Vector[PlannedNode] = nodes.drop(firstOperation max 0)
  val head: PlannedNode = streamNodes.head
  streamNodes.tail.foreach { entry =>
    require(!NodeSemantics.requiresMemory(entry.node),
      "Only element-wise operators and views can follow a stage's first operator")
    if (NodeBuilder.changesOnlyShape(entry.node)) {
      require(entry.input.elements == entry.output.elements && entry.input.bitWidth == entry.output.bitWidth,
        "A view must preserve element count and integer format")
    } else require(entry.input.shape == entry.output.shape, "A chained operator must preserve tensor shape")
  }
  nodes.sliding(2).filter(_.size == 2).foreach { pair =>
    require(pair.head.output == pair.last.input && pair.head.node.outputTensor == pair.last.node.inputTensor,
      "Chained operators must have matching tensors and layouts")
  }
  val input: TensorLayout = nodes.head.input
  val output: TensorLayout = nodes.last.output
  val accessPattern: control.AccessPattern = NodeSemantics.accessPattern(head.node, head.input)
  val hasMemoryOperator: Boolean = NodeSemantics.requiresMemory(head.node)
  def laneWork(lane: Int, parallelism: Int): LaneWork = {
    require(parallelism > 0 && (parallelism & (parallelism - 1)) == 0)
    require(lane >= 0 && lane < parallelism)
    LaneWork(lane, parallelism, (output.elements + parallelism - 1 - lane) / parallelism)
  }
  val outputStorage: StorageLayout = accessPattern match {
    case p: control.Window => StorageLayout.convolution(p)
    case _ => StorageLayout.Packed
  }
}

case class ExecutionPlan(input: TensorLayout, output: TensorLayout, stages: Vector[StagePlan]) {
  val outputStorage: StorageLayout = stages.lastOption.map(_.outputStorage).getOrElse(StorageLayout.Packed)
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
  def viewsEnabled: Boolean = sys.props.get("nn2hl.eliminateViews").forall(_.toBoolean)

  /** Greedy, deterministic grouping; no hardware or model-specific rules. */
  def group(nodes: Seq[PlannedNode], chainOperators: Boolean = true,
            eliminateViews: Boolean = viewsEnabled): Vector[StagePlan] = {
    var groups = Vector.empty[StagePlan]
    var prefix = Vector.empty[PlannedNode]
    var remaining = nodes.toVector
    def sourceStorage: StorageLayout = groups.lastOption.map(_.outputStorage).getOrElse(StorageLayout.Packed)
    def append(entries: Vector[PlannedNode]): Unit = {
      val previous = groups.last
      groups = groups.init :+ previous.copy(nodes = previous.nodes ++ entries)
    }
    // Element-wise tails do not materialize before the next memory-backed head.
    // Look through the entire potential tail, including further shape aliases.
    def compatibleViews: Boolean = remaining.find(n => NodeSemantics.requiresMemory(n.node))
      .forall(next => NodeSemantics.acceptsStorage(next.node, next.input, sourceStorage))
    while (remaining.nonEmpty) {
      val entry = remaining.head
      if (chainOperators && eliminateViews && NodeBuilder.changesOnlyShape(entry.node) &&
          compatibleViews) {
        val (views, rest) = remaining.span(n => NodeBuilder.changesOnlyShape(n.node))
        if (groups.nonEmpty) append(views) else prefix ++= views
        remaining = rest
      } else {
        val chained = chainOperators && groups.nonEmpty &&
          NodeSemantics.capability(entry.node) == OperatorCapability.Elementwise &&
          !NodeBuilder.changesOnlyShape(groups.last.head.node)
        if (chained) append(Vector(entry))
        else groups :+= StagePlan(groups.size, prefix :+ entry, sourceStorage)
        prefix = Vector.empty
        remaining = remaining.tail
      }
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

  def build(model: QuantizedModel, chainOperators: Boolean = chainingEnabled,
            eliminateViews: Boolean = viewsEnabled): ExecutionPlan = {
    val input = inputLayout(model)
    var current = input
    var tensor = model.inputs.head.name
    var nodes = Vector.empty[PlannedNode]
    val produced = scala.collection.mutable.Map(tensor -> input)

    model.nodes.foreach { node =>
      require(node.inputTensor == tensor, s"Two-buffer execution requires a single live chain: '${node.name}' reads '${node.inputTensor}', expected '$tensor'. Branches/skips need a tensor-lifetime allocator.")
      require(!produced.contains(node.outputTensor), s"Tensor '${node.outputTensor}' is produced more than once")
      node match {
        case add: AddNode =>
          val skip = produced.getOrElse(add.input2.tensor,
            throw new IllegalArgumentException(s"${add.name}: Skip tensor '${add.input2.tensor}' has not been produced"))
          require(add.input2.tensor != tensor,
            s"${add.name}: Skip tensor '${add.input2.tensor}' must be distinct from the current A/B tensor")
          require(skip.shape == current.shape,
            s"${add.name}: Skip tensor '${add.input2.tensor}' must have the same shape as the A/B tensor")
          require(add.input2.signed && add.input2.bits == skip.bitWidth,
            s"${add.name}: incompatible signed Skip input format for '${add.input2.tensor}'")
        case _ =>
      }
      val next = NodeSemantics.outputLayout(node, current)
      nodes :+= PlannedNode(node, current, next)
      current = next
      tensor = node.outputTensor
      produced(tensor) = next
    }
    val output = model.outputs.head
    require(output.tensor.getOrElse(output.name) == tensor, "Model output must be the final tensor in the execution chain")
    require(output.shape.nonEmpty && output.shape.head == 1 && output.shape.tail == current.shape, "Model output shape does not match the generated execution plan")
    var stages = group(nodes, chainOperators, eliminateViews)
    val committed = stages.map(stage => stage.nodes.last.node.outputTensor -> stage.index).toMap
    var previousSkipRead = -1
    stages.foreach { stage =>
      stage.head.node match {
        case add: AddNode =>
          val producerIndex = committed.getOrElse(add.input2.tensor,
            throw new IllegalArgumentException(
              s"${add.name}: Skip tensor '${add.input2.tensor}' needs a materialized stage boundary"))
          require(producerIndex < stage.index,
            s"${add.name}: Skip producer for '${add.input2.tensor}' must precede Add")
          require(producerIndex > previousSkipRead,
            s"${add.name}: Skip lifetime for '${add.input2.tensor}' overlaps the preceding Skip lifetime")
          val producer = stages(producerIndex)
          require(producer.outputStorage == stage.inputStorage,
            s"${add.name}: Skip tensor '${add.input2.tensor}' storage must match A/B input storage because both operands share a physical read address")
          stages = stages.updated(producerIndex, producer.copy(saveToSkip = true))
            .updated(stage.index, stages(stage.index).copy(readSkip = true))
          previousSkipRead = stage.index
        case _ =>
      }
    }
    ExecutionPlan(input, current, stages)
  }
}
