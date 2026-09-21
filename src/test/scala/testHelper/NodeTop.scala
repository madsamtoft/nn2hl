package testHelper

import chisel3._
import chisel3.util._

import model._
import topHelper.TensorUtils.tensor

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, operatorMacs: Int = 1) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(tensor(inputShape, SInt(inputWidth.W))))
    val out = Decoupled(tensor(outputShape, SInt(outputWidth.W)))
  })

  val input = HardwareTensor(io.in.bits, inputShape, inputWidth, io.in.valid, io.in.ready)
  val output = ModelBuilder.build(model, node, input, operatorMacs)

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out.bits := output.data
  io.out.valid := output.valid

  output.ready := io.out.ready
}
