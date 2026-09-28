package top

import chisel3._
import chisel3.stage.ChiselStage
import chisel3.util._
import generator._
import model._
import stream.TensorBeat
import config.HardwareConfig._

object ModelTop extends App {
  require(args.length <= 2, "Usage: runMain top.ModelTop [model] [parallelism]")
  val modelName = args.headOption.orElse(sys.props.get("model")).getOrElse("simple_mnist_int8")
  val parallelism = args.lift(1).orElse(sys.props.get("parallelism")).map(_.toInt).getOrElse(1)
  require(parallelism > 0, "Parallelism must be positive")
  println(s"Generating hardware for model: $modelName, parallelism: $parallelism")
  (new ChiselStage).emitSystemVerilog(new ModelTop(modelName, parallelism), Array("--target-dir", s"generated/$modelName"))
}

class ModelTop(modelName: String, parallelism: Int) extends Module {
  require(parallelism > 0, "Parallelism must be positive")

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

  // Tensors cross the top-level boundary as row-major groups of parallelism.
  // laneValid marks padding in the final group and last marks the tensor boundary.
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, activationBitWidth)))
    val out = Decoupled(new TensorBeat(parallelism, activationBitWidth))
  })

  // Construct model graph
  private val input = StreamTensor(io.in.bits, inputShape, activationBitWidth, parallelism, io.in.valid, io.in.ready)
  val output = ModelBuilder.build(model, input, parallelism)

  // Model output
  require(output.shape == outputShape, s"Generated output shape ${output.shape} " + s"does not match model output shape $outputShape")
  require(output.bitWidth == activationBitWidth, s"Generated output width ${output.bitWidth} " + s"does not match top-level output width $activationBitWidth")

  io.out.bits := output.data
  io.out.valid := output.valid
  output.ready := io.out.ready
}
