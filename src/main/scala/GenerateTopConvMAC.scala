import chisel3.stage.ChiselStage
import model.ConvLayerInfo

/** Generate the minimal InfoTable example from a layer-info JSON document. */
object GenerateTopConvMAC extends App {
  require(args.length <= 2, "Usage: GenerateTopConvMAC [layer-info.json] [target-directory]")
  val layerPath = args.headOption.getOrElse("config/conv_layers.json")
  val targetDirectory = args.lift(1).getOrElse("target/generated/conv_mac")
  val layers = ConvLayerInfo.load(layerPath)
  (new ChiselStage).emitSystemVerilog(new TopConvMAC(layers), Array("--target-dir", targetDirectory))
  println(s"Generated TopConvMAC InfoTable example with ${layers.size} entries in $targetDirectory from $layerPath")
}
