import chisel3._
import chisel3.stage.ChiselStage

import model._
import topHelper.DataTypes._
import topHelper.TensorUtils._

object ModelTop extends App {
  require(args.nonEmpty, "Usage: GenerateModelTop <model-name>")

  val modelName = args(0)

  println(s"Generating hardware for model: $modelName")

  (new ChiselStage).emitSystemVerilog(new ModelTop(modelName), Array("--target-dir", s"generated/$modelName"))
}

class ModelTop(modelName: String) extends Module {

  // ==========================================================================
  // Load model
  // ==========================================================================

  private val model = ModelLoader.load(modelName)

  require(model.inputs.length == 1, "Currently only models with one input are supported")
  require(model.outputs.length == 1, "Currently only models with one output are supported")

  private val modelInput = model.inputs.head
  private val modelOutput = model.outputs.head

  // ==========================================================================
  // Top-level shapes
  // ==========================================================================

  require(modelInput.shape.nonEmpty, "Model input shape must not be empty")
  require(modelOutput.shape.nonEmpty, "Model output shape must not be empty")

  require(modelInput.shape.head == 1, "Current hardware generator only supports batch size 1")
  require(modelOutput.shape.head == 1, "Current hardware generator only supports batch size 1")

  private val inputShape = modelInput.shape.tail
  private val outputShape = modelOutput.shape.tail

  // ==========================================================================
  // Top-level IO
  // ==========================================================================

  val io = IO(new Bundle {
    val in = Input(tensor(inputShape, SInt(activationBitWidth.W)))

    val start = Input(Bool())
    val done = Output(Bool())

    val out = Output(tensor(outputShape, SInt(activationBitWidth.W)))
  })

  // ==========================================================================
  // Tensor registry
  // ==========================================================================

  private val tensors = scala.collection.mutable.Map[String, HardwareTensor]()

  tensors(modelInput.name) = HardwareTensor(io.in, inputShape, activationBitWidth, io.start)

  // ==========================================================================
  // Construct model
  // ==========================================================================

  model.nodes.foreach { node =>
    val input = tensors.getOrElse(node.inputTensor, throw new IllegalArgumentException(s"Input tensor '${node.inputTensor}' for node '${node.name}' has not been generated"))

    val output = ModelBuilder.build(model, node, input)

    tensors(node.outputTensor) = output
  }

  // ==========================================================================
  // Model output
  // ==========================================================================

  private val outputTensorName = modelOutput.tensor.getOrElse(modelOutput.name)

  private val generatedOutput = tensors.getOrElse(outputTensorName, throw new IllegalArgumentException(s"Model output tensor '$outputTensorName' has not been generated"))

  require(generatedOutput.shape == outputShape, s"Generated output shape ${generatedOutput.shape} does not match model output shape $outputShape")
  require(generatedOutput.bitWidth == activationBitWidth, s"Generated output width ${generatedOutput.bitWidth} does not match top-level output width $activationBitWidth")

  io.out := generatedOutput.data
  io.done := generatedOutput.valid
}