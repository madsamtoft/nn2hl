package generator

import java.nio.file.Paths
import control.{PoolWindow, Window}
import model._
import org.scalatest.flatspec.AnyFlatSpec

class ExecutionPlanSpec extends AnyFlatSpec {
  behavior of "ExecutionPlan"

  it should "plan the supplied MNIST convolution and linear chain" in {
    val model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/simple_mnist_int8/model.json"))
    val plan = ExecutionPlan.build(model)
    assert(plan.stages.size == model.nodes.size)
    assert(plan.stages.forall(_.nodes.size == 1))
    assert(plan.input.shape == Seq(1, 28, 28))
    assert(plan.output.shape == Seq(10))
    assert(plan.stages.exists(_.accessPattern.isInstanceOf[Window]))
    assert(plan.stages.flatMap(_.nodes).map(_.node.name) == model.nodes.map(_.name))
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
