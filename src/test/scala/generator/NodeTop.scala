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

  if (parallelism > 1) {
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
