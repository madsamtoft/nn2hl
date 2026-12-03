package model

import java.nio.file.Paths
import control.{Sequential, StorageLayout}
import generator.{SchedulingPlan, NodeSemantics, OperatorCapability, TensorLayout}
import org.scalatest.flatspec.AnyFlatSpec

class ResidualSchedulingPlanSpec extends AnyFlatSpec {
  behavior of "residual execution planning"

  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private val shape = Seq(2, 3, 3)
  private val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))

  // Keep the model package convention used by other synthetic QuantizedModel fixtures.
  private def fixture(nodes: Seq[ModelNode], input: Seq[Int] = shape,
                      output: Seq[Int] = shape, bits: Int = 8): QuantizedModel =
    new QuantizedModel("residual_plan", "test", base.parameterFormat,
      Seq(ModelPort("input", 1 +: input, "int8", None)),
      Seq(ModelPort("output", 1 +: output, s"int$bits", Some(nodes.last.outputTensor))),
      nodes, Map("input" -> QuantizationParams(1.0, 0, "int8")), base.parameters)

  private def add(main: String, skip: String, output: String = "sum",
                  outputShape: Seq[Int] = shape, bits: Int = 8): AddNode =
    AddNode("/Add", q.copy(tensor = main, bits = bits, dataType = s"int$bits"),
      q.copy(tensor = skip, bits = bits, dataType = s"int$bits"),
      q.copy(tensor = output, bits = bits, dataType = s"int$bits"), outputShape)

  // A stem followed by two shape-preserving convolutions, ending at the identity Add.
  // Explicit Requantize stages commit the INT8 tensors used by both operands.
  private def identityBlock: Seq[ModelNode] = {
    val template = base.nodes.collectFirst { case n: ConvNode => n }.get
    def conv(name: String, input: String, output: String): Seq[ModelNode] = Seq(
      template.copy(name = name, input = q.copy(tensor = input), output = s"${output}_acc",
        outputShape = shape, weight = template.weight.copy(shape = Seq(2, 2, 1, 1), elements = 4),
        attributes = template.attributes.copy(kernelShape = Seq(1, 1))),
      RequantizeNode(s"$name/requantize", s"${output}_acc", q.copy(tensor = output), RequantizationParams(1.0)))
    conv("/stem/Conv", "input", "skip") ++ conv("/conv1/Conv", "skip", "hidden") ++
      conv("/conv2/Conv", "hidden", "main") :+ add("main", "skip")
  }

  it should "save the committed identity tensor and read it with the current A/B tensor at Add" in {
    val model = fixture(identityBlock)
    val node = model.nodes.last.asInstanceOf[AddNode]
    val plan = SchedulingPlan.build(model, chainOperators = false)
    val saved = plan.stages.filter(_.saveToSkip)
    val readers = plan.stages.filter(_.readSkip)
    assert(saved.size == 1 && readers.size == 1)
    val producer = plan.stages.find(_.nodes.last.node.outputTensor == node.input2.tensor).get
    val consumer = readers.head
    assert(saved.head == producer)
    assert(producer.nodes.last.node.isInstanceOf[RequantizeNode])
    assert(producer.output == TensorLayout(shape, node.input2.bits))
    assert(consumer.head.node == node && consumer.hasMemoryOperator)
    assert(producer.index < consumer.index)
    assert(node.input1.tensor == "main" && node.input1.tensor != node.input2.tensor)
    val main = plan.stages(consumer.index - 1)
    assert(main.nodes.last.node.outputTensor == node.input1.tensor)
    assert(main.output == consumer.head.input)
    assert(consumer.accessPattern == Sequential(shape))
    assert(producer.outputStorage == consumer.inputStorage)
    assert(plan.output == TensorLayout(model.outputs.head.shape.tail, node.output.bits))
    assert(plan.stages.last.nodes.last.node == node)
  }

  it should "give Add memory-backed sequential semantics and its declared output format" in {
    val node = add("main", "skip").copy(output = q.copy(tensor = "sum", bits = 16, dataType = "int16"))
    val input = TensorLayout(shape, 8)
    assert(NodeSemantics.capability(node) == OperatorCapability.MemoryBacked)
    assert(NodeSemantics.accessPattern(node, input) == Sequential(shape))
    assert(NodeSemantics.outputLayout(node, input) == TensorLayout(shape, 16))
    val plan = SchedulingPlan.build(fixture(identityBlock.init :+ node, bits = 16), chainOperators = false)
    assert(plan.output == TensorLayout(shape, 16))
  }

  it should "reject an unknown Skip tensor" in {
    val error = intercept[IllegalArgumentException] {
      SchedulingPlan.build(fixture(identityBlock.init :+ add("main", "missing")), chainOperators = false)
    }
    assert(error.getMessage.contains("Skip tensor 'missing' has not been produced"))
  }

  it should "reject a Skip tensor with a different shape" in {
    val flat = Seq(shape.product)
    val nodes = Seq(ReLUNode("save", "input", "skip"),
      FlattenNode("flatten", "skip", "main", flat, FlattenAttributes(1)),
      add("main", "skip", outputShape = flat))
    val error = intercept[IllegalArgumentException] {
      SchedulingPlan.build(fixture(nodes, output = flat), chainOperators = false)
    }
    assert(error.getMessage.contains("Skip tensor 'skip' must have the same shape as the A/B tensor"))
  }

  it should "retain separate address mappings for equal-shaped Skip operands" in {
    val conv = base.nodes.collectFirst { case n: ConvNode => n }.get
    val prefix = fixture(Seq(conv, ReLUNode("main", conv.outputTensor, "main")),
      input = base.inputs.head.shape.tail, bits = 32)
    val prefixPlan = SchedulingPlan.build(prefix, chainOperators = false)
    assert(prefixPlan.stages.head.output == prefixPlan.stages.last.output)
    assert(prefixPlan.stages.head.outputStorage == StorageLayout.ChannelSpaced(9, 16))
    assert(prefixPlan.stages.last.outputStorage == StorageLayout.Packed)
    val node = add("main", conv.outputTensor, bits = 32)
    val plan = SchedulingPlan.build(fixture(prefix.nodes :+ node, input = prefix.inputs.head.shape.tail, bits = 32),
      chainOperators = false)
    assert(plan.stages.last.inputStorage == StorageLayout.Packed)
    assert(plan.stages.last.skipStorage.contains(StorageLayout.ChannelSpaced(9, 16)))
  }

  it should "reject a second Skip saved before the first Add consumes its tensor" in {
    val nodes = Seq(ReLUNode("save1", "input", "skip1"),
      ReLUNode("save2", "skip1", "skip2"), ReLUNode("main", "skip2", "main"),
      add("main", "skip1", "sum1"), add("sum1", "skip2", "sum2").copy(name = "/Add_1"))
    // The first residual is valid; appending the second Add introduces only the lifetime overlap.
    val first = SchedulingPlan.build(fixture(nodes.init), chainOperators = false)
    assert(first.stages.count(_.saveToSkip) == 1 && first.stages.count(_.readSkip) == 1)
    val error = intercept[IllegalArgumentException] {
      SchedulingPlan.build(fixture(nodes), chainOperators = false)
    }
    assert(error.getMessage.contains("Skip lifetime for 'skip2' overlaps the preceding Skip lifetime"))
  }

  it should "materialize a saved view even when view elimination and chaining are enabled" in {
    val flat = Seq(shape.product)
    val nodes = Seq(ReLUNode("seed", "input", "seed"),
      FlattenNode("saved_view", "seed", "skip", flat, FlattenAttributes(1)),
      ReLUNode("main", "skip", "main"), add("main", "skip", outputShape = flat))
    val plan = SchedulingPlan.build(fixture(nodes, output = flat), chainOperators = true, eliminateViews = true)
    val saved = plan.stages.filter(_.saveToSkip)
    assert(saved.size == 1 && saved.head.nodes.last.node.outputTensor == "skip")
    assert(plan.stages.last.readSkip)
  }

  it should "reject a projection overwriting a still-live identity Skip" in {
    val nodes = Seq(ReLUNode("save1", "input", "skip1"),
      ReLUNode("projection", "skip1", "skip2"), ReLUNode("main", "skip1", "main"),
      add("main", "skip1", "sum1"), add("sum1", "skip2", "sum2").copy(name = "/Add_1"))
    val error = intercept[IllegalArgumentException] {
      SchedulingPlan.build(fixture(nodes), chainOperators = false)
    }
    assert(error.getMessage.contains("Skip lifetime for 'skip2' overlaps the preceding Skip lifetime"))
  }
}
