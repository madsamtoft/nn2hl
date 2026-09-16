package bundles

import chisel3._


class ConvLayerConfig extends Bundle {
  val inChannels = UInt(32.W)
  val outChannels = UInt(32.W)
  val pixelX = UInt(32.W)
  val pixelY = UInt(32.W)
  val kernelSize = UInt(32.W)
  val stride = UInt(32.W)
  val padding = UInt(32.W)
  val outputHeight = UInt(32.W)
  val outputWidth = UInt(32.W)
}
