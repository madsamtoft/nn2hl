package generator

import chisel3._
import model._
import memory.TensorMemory
import control.PipelineControl
import interfaces.TensorStreamIO

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int) extends Module {
  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val input = StreamTensor(io.in, inputShape, inputWidth, parallelism)
  val output = if (NodeBuilder.requiresMemory(node)) {
    val memory = Module(new TensorMemory(inputShape.product, parallelism, inputWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := inputShape.product.U)
    memory.io.write <> io.in
    val pipeline = Module(new PipelineControl(Seq(NodeBuilder.accessPattern(node, TensorLayout(inputShape, inputWidth))), parallelism, inputShape.product, inputWidth))
    val running = RegInit(false.B)
    pipeline.io.start := !running && io.in.fire
    pipeline.io.selection := 0.U
    pipeline.io.sourceIsB := false.B
    when(pipeline.io.start) { running := true.B }
    memory.io.read <> pipeline.io.memory
    val result = NodeBuilder.buildTraversalNode(model, node, TraversalTensor(pipeline.io.out, inputShape, inputWidth, parallelism), parallelism)
    memory.io.read.release := result.port.fire && result.port.bits.last
    when(result.port.fire && result.port.bits.last) {
      assert(!pipeline.io.busy, "Node cannot release storage with a pending traversal")
      running := false.B
    }
    result
  } else {
    NodeBuilder.buildStreamNode(node, input, parallelism)
  }

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out <> output.port
}
