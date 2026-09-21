package bundles

import chisel3._


class ConvLayerConfigBundle extends Bundle {
  val inChannels = UInt(32.W)
  val outChannels = UInt(32.W)
  val pixelX = UInt(32.W)
  val pixelY = UInt(32.W)
  val kernelSize = UInt(32.W)
  val stride = UInt(32.W)
  val padding = UInt(32.W)
  val bias = SInt(32.W) // One shared bias for the layer.
  val outputHeight = UInt(32.W)
  val outputWidth = UInt(32.W)
}

class MemoryBlockIOBundle(val dataW: Int, val addrW: Int) extends Bundle {
  val writeEnable = Input(Bool())
  val writeAddress = Input(UInt(addrW.W))
  val writeData = Input(SInt(dataW.W))
  val readEnable = Input(Bool())
  val readAddress = Input(UInt(addrW.W))
  val readData = Output(SInt(dataW.W))
  val readValid = Output(Bool())
}

class Coordinates3D(val coordWidth: Int = 32) extends Bundle {
  val channel = UInt(coordWidth.W)
  val y = UInt(coordWidth.W)
  val x = UInt(coordWidth.W)
}