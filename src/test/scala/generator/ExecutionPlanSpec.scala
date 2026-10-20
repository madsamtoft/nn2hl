package generator

import java.nio.file.Paths
import control.{PoolWindow, Window, StorageLayout}
import model._
import org.scalatest.flatspec.AnyFlatSpec

class ExecutionPlanSpec extends AnyFlatSpec {
  it should "describe complete lane assignments and distinguish enqueue from commit" in {
    for (lanes <- Seq(1, 2, 4); elements <- Seq(1, 3, 5, 9)) {
      val work = (0 until lanes).map { lane =>
        val count = if (lane >= elements) 0 else (elements - 1 - lane) / lanes + 1
        LaneWork(lane, lanes, count)
      }
      val results = work.flatMap(w => (0 until w.outputs).map(i => w.result(i, i * 16)))
      assert(results.map(_.logicalOutput).sorted == (0 until elements))
      assert(results.count(_.laneLast) == work.count(_.outputs > 0))
      assert(results.forall(r => r.destinationAddress % 16 == 0))
      val complete = work.map(w => LaneCompletion(w.outputs, w.outputs, w.outputs, chainDrained = true))
      assert(LaneCompletion.stageComplete(complete))
      val active = work.indexWhere(_.outputs > 0)
      def blocked(snapshot: LaneCompletion): Unit =
        assert(!LaneCompletion.stageComplete(complete.updated(active, snapshot)))
      val n = work(active).outputs
      blocked(LaneCompletion(n, n, n - 1, chainDrained = true))
      blocked(LaneCompletion(n, n, n, chainDrained = false))
      blocked(LaneCompletion(n, n, n, chainDrained = true, outstanding = LaneOutstanding(activations = 1)))
      blocked(LaneCompletion(n, n, n, chainDrained = true, outstanding = LaneOutstanding(parameters = 1)))
    }
    intercept[IllegalArgumentException] { LaneCompletion(1, 0, 1, chainDrained = true) }
    intercept[IllegalArgumentException] { LaneWork(Int.MaxValue - 1, 2, 2) }
  }

  behavior of "ExecutionPlan"

  it should "group the supplied MNIST operator layouts without constructing hardware" in {
    val model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/simple_mnist_int8/model.json"))
    val input = ExecutionPlan.inputLayout(model)
    val nodes = planned(model.nodes, input.shape)
    val plan = ExecutionPlan(input, nodes.last.output, ExecutionPlan.group(nodes))
    assert(plan.stages.map(_.nodes.map(_.node.nodeType)) == Vector(
      Vector("Conv", "ReLU", "Requantize", "Flatten"), Vector("Linear", "Requantize")))
    val stored = ExecutionPlan(input, nodes.last.output, ExecutionPlan.group(nodes, chainOperators = false))
    assert(stored.stages.size == model.nodes.size)
    assert(stored.stages.forall(_.nodes.size == 1))
    assert(stored.input == plan.input && stored.output == plan.output)
    assert(plan.storageWidth == 8 && stored.storageWidth == 32)
    assert(plan.input.shape == Seq(1, 28, 28))
    assert(plan.output.shape == Seq(10))
    assert(plan.stages.exists(_.accessPattern.isInstanceOf[Window]))
    assert(plan.stages.flatMap(_.nodes).map(_.node.name) == model.nodes.map(_.name))
  }

  private val q = QuantizedTensorSpec("input", "int8", 8, true, 0.1, 0)
  private def planned(nodes: Seq[ModelNode], shape: Seq[Int] = Seq(2, 2, 3)): Vector[PlannedNode] = {
    var layout = TensorLayout(shape, 8)
    nodes.map { node =>
      val next = NodeSemantics.outputLayout(node, layout)
      val entry = PlannedNode(node, layout, next)
      layout = next
      entry
    }.toVector
  }

  it should "group arbitrary element-wise sequences and retain ordered quantization transitions" in {
    val nodes = planned(Seq(
      ReLUNode("r", "input", "r"),
      RequantizeNode("wide", "r", q.copy(tensor = "wide", bits = 16), RequantizationParams(0.5), 3),
      RequantizeNode("narrow", "wide", q.copy(tensor = "narrow"), RequantizationParams(2.0), -7),
      TanhNode("t", q.copy(tensor = "narrow"), q.copy(tensor = "t"), Seq(2, 2, 3)),
      ReLUNode("last", "t", "last")))
    val stages = ExecutionPlan.group(nodes)
    assert(stages.size == 1 && !stages.head.hasMemoryOperator)
    assert(stages.head.nodes == nodes)
    assert(stages.head.nodes.map(_.output.bitWidth) == Vector(8, 16, 8, 8, 8))
    assert(ExecutionPlan.group(nodes) == stages)
    assert(ExecutionPlan.group(nodes, chainOperators = false).size == nodes.size)
  }

  it should "start a stage at every memory-backed input including Softmax's repeated passes" in {
    val shape = Seq(2, 2, 3)
    val nodes = planned(Seq(
      ReLUNode("r", "input", "r"),
      SoftmaxNode("s1", q.copy(tensor = "r"), q.copy(tensor = "s1"), shape, SoftmaxAttributes(0)),
      SoftmaxNode("s2", q.copy(tensor = "s1"), q.copy(tensor = "s2"), shape, SoftmaxAttributes(1)),
      TanhNode("t", q.copy(tensor = "s2"), q.copy(tensor = "t"), shape)))
    val stages = ExecutionPlan.group(nodes)
    assert(stages.map(_.nodes.size) == Vector(1, 1, 2))
    assert(stages.map(_.index) == Vector(0, 1, 2))
    assert(stages.tail.forall(_.hasMemoryOperator))
    assert(stages(1).accessPattern.asInstanceOf[control.Sequential].passes == 3)
  }

  it should "chain across packed Flatten and Reshape while retaining stored comparison stages" in {
    val nodes = planned(Seq(
      ReLUNode("r", "input", "r"),
      FlattenNode("flat", "r", "flat", Seq(12), FlattenAttributes(1)),
      ReLUNode("r2", "flat", "r2"),
      ReshapeNode("shape", "r2", "shape", Seq(1, 3, 4), Seq(3, 4), 0),
      ReLUNode("r3", "shape", "r3")))
    assert(ExecutionPlan.group(nodes).map(_.nodes.size) == Vector(5))
    assert(ExecutionPlan.group(nodes, eliminateViews = false).map(_.nodes.size) == Vector.fill(5)(1))
    assert(ExecutionPlan.group(Vector.empty).isEmpty)
  }

  it should "eliminate consecutive packed input and output views without a stored stage" in {
    val nodes = planned(Seq(
      FlattenNode("flat", "input", "flat", Seq(12), FlattenAttributes(1)),
      ReshapeNode("reshape", "flat", "output", Seq(1, 3, 4), Seq(3, 4), 0)))
    assert(ExecutionPlan.group(nodes).isEmpty)
    val operation = ReLUNode("relu", "output", "relu")
    val stages = ExecutionPlan.group(nodes :+ PlannedNode(operation, nodes.last.output, nodes.last.output))
    assert(stages.size == 1 && stages.head.head.node == operation)
    assert(stages.head.accessPattern == control.Sequential(Seq(3, 4)))
  }

  it should "retain original physical blocks across flattened aliases and decide window fallback statically" in {
    val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
    val flat = FlattenNode("flat", "conv", "flat", Seq(18), FlattenAttributes(1))
    def entries(shape: Seq[Int]): Vector[PlannedNode] = {
      val view = ReshapeNode("shape", "flat", "shape", 1 +: shape, shape, 0)
      val positive = ReLUNode("positive", "shape", "positive")
      val format = q.copy(tensor = "positive")
      val pool = MaxPoolNode("pool", format, format.copy(tensor = "pool"), shape,
        MaxPoolAttributes(Seq(1, 1), Seq(0, 0, 0, 0), Seq(1, 1)))
      planned(base.nodes ++ Seq(flat, view, positive, pool), Seq(1, 4, 4))
    }
    val compatible = entries(Seq(2, 1, 9))
    val stages = ExecutionPlan.group(compatible)
    assert(stages.size == 2)
    assert(stages.head.output.shape == Seq(2, 1, 9))
    assert(stages.last.inputStorage == StorageLayout.ChannelSpaced(9, 16))
    assert(stages.last.inputStorage.channelStride(stages.last.head.input.shape).contains(16))
    assert(ExecutionPlan.group(compatible) == stages)
    val fallback = ExecutionPlan.group(entries(Seq(1, 3, 6)))
    assert(fallback.size == 4)
    assert(fallback(1).head.node == flat)
    assert(fallback(1).outputStorage == StorageLayout.Packed)
    assert(fallback.last.inputStorage == StorageLayout.Packed)
  }

  it should "reject a stream tail that reads a different tensor or changes shape" in {
    val entries = planned(Seq(ReLUNode("r", "input", "r"), ReLUNode("s", "r", "s")))
    intercept[IllegalArgumentException] {
      StagePlan(0, entries.updated(1, entries(1).copy(node = ReLUNode("s", "other", "s"))))
    }
    intercept[IllegalArgumentException] {
      StagePlan(0, entries.updated(1, entries(1).copy(output = TensorLayout(Seq(12), 8))))
    }
  }

  it should "plan the supplied tiny convolution without constructing hardware" in {
    val model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/tiny_conv_int8/model.json"))
    val plan = ExecutionPlan.build(model)
    assert(plan.input.shape == Seq(1, 4, 4))
    assert(plan.output.shape == Seq(1, 3, 3))
    assert(plan.stages.head.accessPattern.asInstanceOf[Window].taps == 4)
  }
  it should "plan a pooling stage without constructing a convolution traversal" in {
    val format = QuantizedTensorSpec("input", "int8", 8, true, 0.1, 0)
    val node = MaxPoolNode("pool", format, format.copy(tensor = "output"),
      Seq(2, 2, 2), MaxPoolAttributes(Seq(2, 2), Seq(0, 0, 0, 0), Seq(2, 2)))
    val input = TensorLayout(Seq(2, 4, 4), 8)
    val stage = StagePlan(0, Vector(PlannedNode(node, input, NodeSemantics.outputLayout(node, input))))
    val p = stage.accessPattern.asInstanceOf[PoolWindow]
    assert(p.channels == 2 && p.taps == 4 && p.bitWidth == 8)
    assert(stage.output.shape == Seq(2, 2, 2))
  }
}
