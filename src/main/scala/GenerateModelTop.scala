import chisel3.stage.ChiselStage

object GenerateModelTop extends App {
  require(args.nonEmpty, "Usage: GenerateModelTop <model-name>")

  val modelName = args(0)

  println(s"Generating hardware for model: $modelName")

  (new ChiselStage).emitSystemVerilog(new ModelTop(modelName), Array("--target-dir", s"generated/$modelName"))
}