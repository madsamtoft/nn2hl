package generator

import chisel3._
import model._
import interfaces.TensorStreamIO

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int) extends Module {
  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  val input = StreamTensor(io.in, inputShape, inputWidth, parallelism)
  val output = NodeBuilder.build(model, node, input, parallelism)

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out <> output.port
}
