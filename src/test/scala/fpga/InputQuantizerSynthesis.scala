package fpga

import chisel3.stage.ChiselStage
import java.nio.file.{Files, Paths}
import java.nio.charset.StandardCharsets

/** Bounded wrapper-only synthesis fixture; never builds/programs a board. */
object InputQuantizerSynthesis extends App {
  require(args.length == 2, "Usage: Test / runMain fpga.InputQuantizerSynthesis model newOutputDirectory")
  val root = Paths.get(args(1))
  require(!Files.exists(root), "Preserve earlier synthesis evidence; use a new output directory")
  val config = InputConfiguration.generate(args(0), "raw-uint8", Some("mnist-totensor-f32-v1"))
  val table = InputConfiguration.table(config)
  Files.createDirectories(root)
  Files.write(root.resolve("input-config.json"), config.getBytes(StandardCharsets.UTF_8))
  for ((mode, lut) <- Seq("quantized" -> None, "raw-uint8" -> table)) {
    (new ChiselStage).emitSystemVerilog(new TensorUartBridge(784, 10, 1, 100000000, top.FPGATop.DefaultBaudRate, lut),
      Array("--target-dir", root.resolve(mode).toString))
  }
}
