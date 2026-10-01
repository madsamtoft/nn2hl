package generator

import chisel3._
import model._
import memory.{TensorMemory, TensorReadRequestRegister}
import interfaces.TensorStreamIO

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int) extends Module {
  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val input = StreamTensor(io.in, inputShape, inputWidth, parallelism)
  val output = if (NodeBuilder.requiresMemory(node)) {
    val memory = Module(new TensorMemory(inputShape.product, parallelism, inputWidth))
    memory.io.clear := false.B
    memory.io.length := inputShape.product.U
    memory.io.write <> io.in
    val request = Module(new TensorReadRequestRegister(parallelism, inputShape.product, inputWidth))
    memory.io.read <> request.io.out
    NodeBuilder.buildMemoryNode(model, node, MemoryTensor(request.io.in, inputShape, inputWidth, parallelism), parallelism)
  } else {
    NodeBuilder.buildStreamNode(node, input, parallelism)
  }

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out <> output.port
}
