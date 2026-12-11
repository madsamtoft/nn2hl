package generator

import chisel3._
import config.NumericalPrecision
import model._
import operators._
import interfaces.TensorStreamIO
import testutil.OperatorStorage

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int,
              precision: NumericalPrecision = NumericalPrecision.fromSystemProperties) extends Module {
  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))
  // An isolated Add has two saved operands. They form one accepted input packet;
  // full-model tests separately exercise their A/B and Skip memory ownership.
  val skip = node match {
    case add: AddNode => Some(IO(Input(Vec(parallelism, SInt(add.input2.bits.W)))))
    case _ => None
  }

  if (skip.isDefined) {
    val add = node.asInstanceOf[AddNode]
    require(inputShape == add.outputShape && outputShape == add.outputShape)
    require(inputWidth == add.input1.bits && outputWidth == add.output.bits)
    val operands = config.MemoryPipelining.addOperandPlan(config.MemoryPipelining.enabled,
      parallelism, add.input1.bits, add.input2.bits)
    val lanes = Seq.fill(parallelism)(Module(new QuantizedAdd(add,
      precision.requantizeFractionalBits, pipelineOperands = operands.registered)))
    for ((lane, index) <- lanes.zipWithIndex) {
      lane.io.in.valid := io.in.valid
      lane.io.in.bits.data(0) := io.in.bits.data(index)
      lane.io.in.bits.laneValid(0) := io.in.bits.laneValid(index)
      lane.io.in.bits.last := io.in.bits.last
      lane.skip := skip.get(index)
      lane.io.out.ready := io.out.ready
      io.out.bits.data(index) := lane.io.out.bits.data(0)
      io.out.bits.laneValid(index) := lane.io.out.bits.laneValid(0)
      assert(lane.io.in.ready === lanes.head.io.in.ready, "Isolated Add input lanes diverged")
      assert(lane.io.out.valid === lanes.head.io.out.valid, "Isolated Add output lanes diverged")
      when(lane.io.out.valid) {
        assert(lane.io.out.bits.last === lanes.head.io.out.bits.last, "Isolated Add last lanes diverged")
      }
    }
    io.in.ready := lanes.head.io.in.ready
    io.out.valid := lanes.head.io.out.valid
    io.out.bits.last := lanes.head.io.out.bits.last
  } else if (parallelism > 1) {
    // Execute an isolated node through the production banked stage, including
    // scalar fallbacks. Its saved node vectors retain their original formats.
    val isolated = NodeReferenceModel(model, node, inputShape, inputWidth, outputShape, outputWidth)
    val executor = Module(new ModelExecutor(isolated, parallelism, precision))
    executor.io.in <> io.in
    io.out <> executor.io.out
  } else {
    val input = StreamTensor(io.in, inputShape, inputWidth, parallelism)
    val output = if (NodeSemantics.requiresMemory(node)) {
      require(parallelism == 1)
      val storage = Module(new OperatorStorage(NodeSemantics.accessPattern(node,
        TensorLayout(inputShape, inputWidth)), outputShape.product, inputWidth, outputWidth))
      storage.io.in <> io.in
      val result = NodeBuilder.buildTraversalNode(model, node,
        TraversalTensor(storage.io.taps, inputShape, inputWidth, parallelism), parallelism, precision)
      storage.io.results <> result.port
      StreamTensor(storage.io.out, outputShape, outputWidth, parallelism)
    } else {
      NodeBuilder.buildStreamNode(node, input, parallelism, precision)
    }

    require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " +
      s"got ${output.shape.mkString("[", ", ", "]")}")
    require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")
    io.out <> output.port
  }
}
