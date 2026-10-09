package top

import chisel3._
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
  private val plan = ExecutionPlan.build(model)
  val io = IO(new TensorStreamIO(parallelism, plan.input.bitWidth, plan.output.bitWidth))
  private val executor = Module(new ModelExecutor(model, parallelism, precision))
  executor.io.in <> io.in
  io.out <> executor.io.out
}
