package generator

import chisel3._
import model._
import memory.TensorMemory
import interfaces.TensorStreamIO

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int) extends Module {
  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val input = StreamTensor(io.in, inputShape, inputWidth, parallelism)
  val output = if (NodeSemantics.requiresMemory(node)) {
    val memory = Module(new TensorMemory(inputShape.product, parallelism, inputWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := inputShape.product.U)
    memory.io.write <> io.in
    val running = RegInit(false.B)
    val start = !running && io.in.fire && io.in.bits.last
    val (read, busy) = MemoryConnections.read(NodeSemantics.accessPattern(node,
      TensorLayout(inputShape, inputWidth)), start, memory.io.read,
      parallelism, inputShape.product, inputWidth)
    when(start) { running := true.B }
    val result = NodeBuilder.buildTraversalNode(model, node,
      TraversalTensor(read, inputShape, inputWidth, parallelism), parallelism)
    memory.io.read.release := result.port.fire && result.port.bits.last
    when(result.port.fire && result.port.bits.last) {
      assert(!busy || (read.fire && read.bits.last), "Input must finish before releasing storage")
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
