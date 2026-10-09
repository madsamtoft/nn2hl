package top

import chisel3._
import chisel3.stage.ChiselStage
import config.{HardwareConfig, NumericalPrecision}
import HardwareConfig._
import fpga.TensorUartBridge
import model.ModelLoader
import generator.ExecutionPlan

class FPGATop(modelName: String, parallelism: Int, clockFrequencyHz: Int = 100000000, baudRate: Int = 115200,
              precision: NumericalPrecision = NumericalPrecision.fromSystemProperties) extends RawModule {
  require(parallelism > 0, "Parallelism must be positive")
  require(activationBitWidth == 8, "The UART protocol uses one byte per int8 activation")

  val FPGA_CLK = IO(Input(Clock()))
  val RESET = IO(Input(Bool()))
  val UART1_RX = IO(Input(Bool()))
  val UART1_TX = IO(Output(Bool()))

  private val metadata = ModelLoader.load(modelName)
  private val execution = ExecutionPlan.build(metadata)
  require(execution.input.bitWidth == 8 && execution.output.bitWidth == 8, "UART transport requires signed 8-bit model inputs and outputs")
  require(metadata.inputs.length == 1 && metadata.outputs.length == 1, "FPGATop requires one input and one output tensor")

  private def elements(shape: Seq[Int]): Int = {
    require(shape.nonEmpty && shape.head == 1 && shape.forall(_ > 0), "Expected a positive tensor shape with batch size 1")
    val count = shape.map(x => BigInt(x)).product
    require(count < Int.MaxValue, "Tensor is too large for the frame buffer")
    count.toInt
  }

  private val inputElements = elements(metadata.inputs.head.shape)
  private val outputElements = elements(metadata.outputs.head.shape)

  // Capture active-high RESET asynchronously and release it through two flops.
  // The Bool signal below gives the model and UART logic synchronous reset.
  private val modelReset = withClockAndReset(FPGA_CLK, RESET.asAsyncReset) {
    val resetMeta = RegInit(true.B)
    val resetSync = RegInit(true.B)
    resetMeta := false.B
    resetSync := resetMeta
    dontTouch(resetMeta)
    dontTouch(resetSync)
    resetSync
  }

  withClockAndReset(FPGA_CLK, modelReset) {
    val network = Module(new ModelTop(modelName, parallelism, precision))
    val bridge = Module(new TensorUartBridge(inputElements, outputElements, parallelism, clockFrequencyHz, baudRate))
    bridge.io.rx := UART1_RX
    UART1_TX := bridge.io.tx
    network.io.in <> bridge.io.modelIn
    bridge.io.modelOut <> network.io.out
  }
}

object FPGATop extends App {
  require(args.length <= 4, "Usage: runMain top.FPGATop [model] [parallelism] [clockFrequencyHz] [baudRate]")
  val modelName = args.headOption.orElse(sys.props.get("A_Other/model")).getOrElse("simple_mnist_int8")
  val parallelism = args.lift(1).orElse(sys.props.get("parallelism")).map(_.toInt).getOrElse(1)
  val clockFrequencyHz = args.lift(2).orElse(sys.props.get("clockFrequencyHz")).map(_.toInt).getOrElse(100000000)
  val baudRate = args.lift(3).orElse(sys.props.get("baudRate")).map(_.toInt).getOrElse(115200)
  val targetDir = s"generated/fpga/$modelName/p$parallelism"
  println(s"Generating FPGATop: model=$modelName, parallelism=$parallelism, clock=$clockFrequencyHz Hz, baud=$baudRate")
  val precision = NumericalPrecision.fromSystemProperties
  (new ChiselStage).emitSystemVerilog(new FPGATop(modelName, parallelism, clockFrequencyHz, baudRate, precision), Array("--target-dir", targetDir))
}
