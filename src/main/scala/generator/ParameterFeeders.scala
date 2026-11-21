package generator

import chisel3._
import chisel3.util._
import config.HardwareConfig._
import interfaces.TraversalOperatorIO
import memory.ParameterMemory
import operators.{Conv, Linear}
import stream.TensorStream.counterWidth

/** P=1 compatibility wiring. Owns the original full-tensor parameter traversal;
  * Conv itself knows only reduction boundaries and scalar parameter responses.
  * Future lanes instantiate the scalar core, not a copy of this ROM owner.
  */
class StoredConv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                 padding: Int, weightFile: String, biasFile: String) extends Module {
  require(inChannels > 0 && outChannels > 0 && height > 0 && width > 0)
  require(kernelSize > 0 && stride > 0 && padding >= 0)
  require(height + 2 * padding >= kernelSize && width + 2 * padding >= kernelSize)
  private val planeSize = ((height + 2 * padding - kernelSize) / stride + 1) *
    ((width + 2 * padding - kernelSize) / stride + 1)
  private val taps = inChannels * kernelSize * kernelSize
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val core = Module(new Conv(taps))
  core.io <> io

  private val outputChannel = RegInit(0.U(counterWidth(outChannels).W))
  private val planePosition = RegInit(0.U(counterWidth(planeSize).W))
  private val weightAddress = RegInit(0.U(counterWidth(outChannels * taps).W))
  private val lastPosition = planePosition === (planeSize - 1).U
  private val tapAccepted = io.in.fire
  private val windowCompleted = tapAccepted && io.in.bits.endGroup
  private val channelCompleted = windowCompleted && lastPosition
  private val reuseKernel = io.in.bits.endGroup && !lastPosition
  private val finalTap = io.in.bits.last

  val weightMem = Module(new ParameterMemory(weightBitWidth, outChannels * taps, weightFile))
  val biasMem = Module(new ParameterMemory(biasBitWidth, outChannels, biasFile))
  weightMem.io.clock := clock
  biasMem.io.clock := clock
  weightMem.io.enable := tapAccepted
  weightMem.io.address := weightAddress
  biasMem.io.enable := tapAccepted && io.in.bits.first
  biasMem.io.address := outputChannel
  core.parameters.weight := weightMem.io.data.asSInt
  core.parameters.bias := biasMem.io.data.asSInt

  when(tapAccepted) {
    when(finalTap) {
      weightAddress := 0.U
    }.elsewhen(reuseKernel) {
      weightAddress := weightAddress - (taps - 1).U
    }.otherwise {
      weightAddress := weightAddress + 1.U
    }
  }

  when(windowCompleted) {
    planePosition := Mux(lastPosition, 0.U, planePosition + 1.U)
  }

  when(channelCompleted) {
    outputChannel := Mux(finalTap, 0.U, outputChannel + 1.U)
  }
}

/** Original enabled one-cycle ROMs and address updates, with no added buffering.
  * Linear's consume notification preserves the non-power-of-two address cone:
  * it advances on the original accumulate clock, independently of ROM enable.
  */
class StoredLinear(inFeatures: Int, outFeatures: Int, weightFile: String, biasFile: String) extends Module {
  require(inFeatures > 0 && outFeatures > 0)
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val core = Module(new Linear(inFeatures))
  core.io <> io
  private val outputIndex = RegInit(0.U(counterWidth(outFeatures).W))
  val weightMem = Module(new ParameterMemory(weightBitWidth, outFeatures * inFeatures, weightFile))
  val biasMem = Module(new ParameterMemory(biasBitWidth, outFeatures, biasFile))
  weightMem.io.clock := clock
  biasMem.io.clock := clock
  val weightAddress = if (isPow2(inFeatures) || outFeatures == 1) {
    outputIndex * inFeatures.U + core.parameterProgress.feature
  } else {
    val address = RegInit(0.U(counterWidth(outFeatures * inFeatures).W))
    when(core.parameterProgress.valid) {
      address := Mux(core.parameterProgress.last, 0.U, address + 1.U)
    }
    address
  }
  weightMem.io.enable := io.in.fire && io.in.bits.laneValid(0)
  weightMem.io.address := weightAddress
  biasMem.io.enable := io.in.fire && io.in.bits.first && io.in.bits.laneValid(0)
  biasMem.io.address := outputIndex
  core.parameters.weight := weightMem.io.data.asSInt
  core.parameters.bias := biasMem.io.data.asSInt
  when(io.out.fire) { outputIndex := Mux(io.out.bits.last, 0.U, outputIndex + 1.U) }
}
