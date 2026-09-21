package testHelper

import chisel3._

import model._
import topHelper.TensorUtils.tensor

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, operatorMacs: Int = 1) extends Module {
  val io = IO(new Bundle {
    val in = Input(tensor(inputShape, SInt(inputWidth.W)))

    val start = Input(Bool())
    val done = Output(Bool())

    val out = Output(tensor(outputShape, SInt(outputWidth.W)))
  })

  val input = HardwareTensor(io.in, inputShape, inputWidth, io.start)
  val output = ModelBuilder.build(model, node, input, operatorMacs)

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out := output.data
  io.done := output.valid
}
