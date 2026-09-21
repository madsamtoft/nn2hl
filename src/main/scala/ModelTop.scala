import chisel3._
import chisel3.util._
import chisel3.stage.ChiselStage

import model._
import topHelper.DataTypes._
import topHelper.TensorUtils._

object ModelTop extends App {
  val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  val operatorMacs = sys.props.get("operatorMacs").map(_.toInt).getOrElse(1)
  println(s"Generating hardware for model: $modelName")
  (new ChiselStage).emitSystemVerilog(new ModelTop(modelName, operatorMacs), Array("--target-dir", s"generated/$modelName"))
}

class ModelTop(modelName: String, operatorMacs: Int) extends Module {
  // Load model
  private val model = ModelLoader.load(modelName)

  require(model.inputs.length == 1, "Currently only models with one input are supported")
  require(model.outputs.length == 1, "Currently only models with one output are supported")

  private val modelInput = model.inputs.head
  private val modelOutput = model.outputs.head

  // Top-level shapes
  require(modelInput.shape.nonEmpty, "Model input shape must not be empty")
  require(modelOutput.shape.nonEmpty, "Model output shape must not be empty")

  require(modelInput.shape.head == 1, "Current hardware generator only supports batch size 1")
  require(modelOutput.shape.head == 1, "Current hardware generator only supports batch size 1")

  private val inputShape = modelInput.shape.tail
  private val outputShape = modelOutput.shape.tail

  // Top-level IO
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(tensor(inputShape, SInt(activationBitWidth.W))))
    val out = Decoupled((tensor(outputShape, SInt(activationBitWidth.W))))
  })

  // Construct model graph
  private val input = HardwareTensor(io.in.bits, inputShape, activationBitWidth, io.in.valid, io.in.ready)
  private val graph = ModelGraph.build(model, input, operatorMacs)
  private val output = graph.output

  // Model output
  require(output.shape == outputShape, s"Generated output shape ${output.shape} " + s"does not match model output shape $outputShape")
  require(output.bitWidth == activationBitWidth, s"Generated output width ${output.bitWidth} " + s"does not match top-level output width $activationBitWidth")

  io.out.bits := output.data
  io.out.valid := output.valid

  output.ready := io.out.ready
}