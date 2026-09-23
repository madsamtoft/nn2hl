package testHelper

import chisel3._
import chisel3.util._

import model._
import operators.operatorHelper.StreamTypes.TensorBeat

class NodeTop(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
              outputShape: Seq[Int], outputWidth: Int, parallelism: Int) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, inputWidth)))
    val out = Decoupled(new TensorBeat(parallelism, outputWidth))
  })

  val input = HardwareTensor(io.in.bits, inputShape, inputWidth, parallelism, io.in.valid, io.in.ready)
  val output = ModelBuilder.build(model, node, input, parallelism)

  require(output.shape == outputShape, s"Expected output shape ${outputShape.mkString("[", ", ", "]")}, " + s"got ${output.shape.mkString("[", ", ", "]")}")
  require(output.bitWidth == outputWidth, s"Expected output width $outputWidth, got ${output.bitWidth}")

  io.out.bits := output.data
  io.out.valid := output.valid

  output.ready := io.out.ready
}
