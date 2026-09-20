package testHelper

import chisel3._

import model._
import topHelper.TensorUtils.tensor
import ModelBuilder._

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int, outputShape: Seq[Int], outputWidth: Int) extends Module {
  val io = IO(new Bundle {
    val in = Input(tensor(inputShape, SInt(inputWidth.W)))
    val out = Output(tensor(outputShape, SInt(outputWidth.W)))
  })

  val input = HardwareTensor(io.in, inputShape, inputWidth)
  val output = ModelBuilder.build(model, node, input)

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out := output.data
}
