package operators

import chisel3._
import bundles.ConvLayerConfig

/** First step only: load and hold the layer configuration. */
class ConvMAC extends Module {
  val io = IO(new Bundle {
    val info = Input(new ConvLayerConfig)
    val load = Input(Bool())
    val activeInfo = Output(new ConvLayerConfig)
    val loaded = Output(Bool())
  })

  val info = RegInit(0.U.asTypeOf(new ConvLayerConfig))
  val loaded = RegInit(false.B)
  when(io.load) {
    info := io.info
    loaded := true.B
  }
  io.activeInfo := info
  io.loaded := loaded
}
