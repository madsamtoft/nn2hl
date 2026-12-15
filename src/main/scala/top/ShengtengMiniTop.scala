package top

import chisel3._
import chisel3.stage.ChiselStage
import config.NumericalPrecision
import fpga.ClockGenerator
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

/** Physical board boundary: 50 MHz input, active-low reset, one internal domain. */
class ShengtengMiniTop(modelName: String, parallelism: Int, clockFrequencyHz: Int = 100000000, baudRate: Int = FPGATop.DefaultBaudRate,
                     precision: NumericalPrecision = NumericalPrecision.fromSystemProperties, inputTable: Option[Seq[Int]] = None) extends RawModule {
  val FPGA_CLK = IO(Input(Clock()))
  val RESET = IO(Input(Bool()))
  val UART1_RX = IO(Input(Bool()))
  val UART1_TX = IO(Output(Bool()))

  val clockGenerator = Module(new ClockGenerator)
  clockGenerator.io.clk_in := FPGA_CLK
  clockGenerator.io.reset := !RESET

  val design = Module(new FPGATop(modelName, parallelism, clockFrequencyHz, baudRate, precision, inputTable))
  design.FPGA_CLK := clockGenerator.io.clk_out
  // FPGATop owns asynchronous assertion and two-flop synchronous release.
  design.RESET := !RESET || !clockGenerator.io.locked
  design.UART1_RX := UART1_RX
  UART1_TX := design.UART1_TX
}

object ShengtengMiniTop extends App {
  require(args.length >= 2 && args.length <= 7,
    "Usage: runMain top.ShengtengMiniTop model parallelism [outputMHz] [baudRate] [targetDir] [inputMode] [inputContract]")
  val modelName = args(0)
  val parallelism = args(1).toInt
  val frequency = BigDecimal(args.lift(2).getOrElse("100")) * 1000000
  require(frequency.isWhole && frequency > 0 && frequency <= Int.MaxValue,
    "Output frequency must be a positive integral number of Hz fitting Int")
  val baudRate = args.lift(3).map(_.toInt).getOrElse(FPGATop.DefaultBaudRate)
  val targetDir = args.lift(4).getOrElse(s"generated/fpga/$modelName/p$parallelism")
  val inputConfiguration = fpga.InputConfiguration.generate(modelName, args.lift(5).getOrElse("quantized"), args.lift(6))
  (new ChiselStage).emitSystemVerilog(new ShengtengMiniTop(modelName, parallelism, frequency.toInt, baudRate,
    inputTable = fpga.InputConfiguration.table(inputConfiguration)),
    Array("--target-dir", targetDir))
  Files.write(Paths.get(targetDir, "input-config.json"), inputConfiguration.getBytes(StandardCharsets.UTF_8))
  val schedulingPlan = generator.SchedulingPlan.build(model.ModelLoader.load(modelName))
  val pipelineMetadata = config.MemoryPipelining.metadata(parallelism, schedulingPlan.capacity,
    sys.props.get("nn2hl.dualPortActivation").exists(_.toBoolean), schedulingPlan.storageWidth,
    schedulingPlan.stages.map(generator.BankedStageScheduler.lanes(_, parallelism)),
    schedulingPlan.stages.map(stage => generator.StageScheduler.resultPipelinePlan(stage,
      generator.BankedStageScheduler.lanes(stage, parallelism), config.MemoryPipelining.enabled)),
    schedulingPlan.stages.collect { case stage if stage.accessPattern.isInstanceOf[control.Window] =>
      val p = stage.accessPattern.asInstanceOf[control.Window]
      stage.index -> config.MemoryPipelining.replayPlan(config.MemoryPipelining.enabled && parallelism > 1,
        generator.BankedStageScheduler.lanes(stage, parallelism), p.taps, stage.input.bitWidth)
    },
    schedulingPlan.stages.flatMap(stage => generator.StageScheduler.addOperandPipelinePlan(stage,
      generator.BankedStageScheduler.lanes(stage, parallelism), config.MemoryPipelining.enabled)
      .map(stage.index -> _)),
    sharedRequantizers = if (parallelism > 1) generator.RequantizeSharing.groups(schedulingPlan.stages, parallelism).size else 0)
  println(s"Model: $modelName parallelism: $parallelism memory pipeline: $pipelineMetadata")
  Files.write(Paths.get(targetDir, "memory-pipeline.json"), pipelineMetadata.getBytes(StandardCharsets.UTF_8))
  // Direct Vivado builds must reject RTL with a stale UART clock divisor.
  Files.write(Paths.get(targetDir, "clock-output-hz.txt"),
    s"${frequency.toInt}\n".getBytes(StandardCharsets.US_ASCII))
}
