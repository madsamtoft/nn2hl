package top

import chisel3._
import chisel3.util._
import chisel3.stage.ChiselStage
import config.NumericalPrecision
import generator._
import model._
import interfaces.TensorStreamIO

object ModelTop extends App {
  require(args.length <= 2, "Usage: runMain top.ModelTop [model] [parallelism]")
  val modelName = args.headOption.orElse(sys.props.get("A_Other/model")).getOrElse("simple_mnist_int8")
  val parallelism = args.lift(1).orElse(sys.props.get("parallelism")).map(_.toInt).getOrElse(1)
  require(parallelism > 0, "Parallelism must be positive")
  println(s"Generating hardware for model: $modelName, parallelism: $parallelism")
  val precision = NumericalPrecision.fromSystemProperties
  (new ChiselStage).emitSystemVerilog(new ModelTop(modelName, parallelism, precision), Array("--target-dir", s"generated/$modelName"))
}

class ModelTop(modelName: String, parallelism: Int,
               precision: NumericalPrecision = NumericalPrecision.fromSystemProperties) extends Module {
  private val model = ModelLoader.load(modelName)
  private val plan = SchedulingPlan.build(model)
  val io = IO(new TensorStreamIO(parallelism, plan.input.bitWidth, plan.output.bitWidth))
  val inferenceCycles = IO(Output(Valid(UInt(64.W))))
  private val executor = Module(new ModelExecutor(model, parallelism, precision))
  executor.io.in <> io.in
  io.out <> executor.io.out

  // Start edge sets zero; each subsequent execution edge, including completion,
  // increments once. A view-only model starts/completes on the same edge: zero.
  // Freeze before output reads/serialization; saturation prevents silent wrap.
  private val cycles = RegInit(0.U(64.W))
  private val counting = RegInit(false.B)
  private val measured = RegInit(false.B)
  when(executor.io.status.inferenceStarted) {
    cycles := 0.U
    counting := !executor.io.status.inferenceCompleted
    measured := executor.io.status.inferenceCompleted
  }.elsewhen(counting) {
    when(!cycles.andR) { cycles := cycles + 1.U }
    when(executor.io.status.inferenceCompleted) {
      counting := false.B
      measured := true.B
    }
  }
  inferenceCycles.valid := measured
  inferenceCycles.bits := cycles
}
