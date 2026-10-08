package testutil

import chisel3._
import chiseltest._
import control.{Window, WindowConfig}

/** Drives a precomputed WindowConfig row in controller-level tests. */
object WindowConfigPokes {
  def poke(config: WindowConfig, pattern: Window, readStride: Int = -1): Unit = {
    val v = WindowConfig.values(pattern, readStride)
    config.geometry.inChannels.poke(v.inChannels.U)
    config.geometry.outChannels.poke(v.outChannels.U)
    config.geometry.height.poke(v.height.U)
    config.geometry.inputWidth.poke(v.inputWidth.U)
    config.geometry.kernelSize.poke(v.kernelSize.U)
    config.geometry.stride.poke(v.stride.U)
    config.geometry.padding.poke(v.padding.U)
    config.geometry.outputHeight.poke(v.outputHeight.U)
    config.geometry.outputWidth.poke(v.outputWidth.U)
    config.geometry.inputStorageElements.poke(v.inputStorageElements.U)
    config.traversal.lastInputChannel.poke(v.lastInputChannel.U)
    config.traversal.lastKernelIndex.poke(v.lastKernelIndex.U)
    config.traversal.lastOutputChannel.poke(v.lastOutputChannel.U)
    config.traversal.lastOutputY.poke(v.lastOutputY.U)
    config.traversal.lastOutputX.poke(v.lastOutputX.U)
    config.address.initialAddress.poke(v.initialAddress.S)
    config.address.inputChannelAddressDelta.poke(v.inputChannelAddressDelta.S)
    config.address.kernelRowAddressDelta.poke(v.kernelRowAddressDelta.S)
    config.address.outputXAddressDelta.poke(v.outputXAddressDelta.S)
    config.address.outputYAddressDelta.poke(v.outputYAddressDelta.S)
    config.address.outputChannelAddressDelta.poke(v.outputChannelAddressDelta.S)
    config.address.initialCoordinate.poke(v.initialCoordinate.S)
    config.address.kernelResetCoordinateDelta.poke(v.kernelResetCoordinateDelta.S)
    config.address.outputXCoordinateDelta.poke(v.outputXCoordinateDelta.S)
    config.address.outputYCoordinateXDelta.poke(v.outputYCoordinateXDelta.S)
    config.address.outputYCoordinateYDelta.poke(v.outputYCoordinateYDelta.S)
    config.output.channelStride.poke(v.outputChannelStride.U)
    config.output.lastPosition.poke(v.lastOutputPosition.U)
  }
}
