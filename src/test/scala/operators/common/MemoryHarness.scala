package operators.common

import chisel3._
import chisel3.util._
import memory._
import operators._
import stream.TensorTransfer
import config.HardwareConfig._

object MemoryHarness {
  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
    private val elements = inChannels * height * width

    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorTransfer(parallelism, activationBitWidth)))
      val out = Decoupled(new TensorTransfer(parallelism, accumulatorBitWidth))
    })

    val memory = Module(new TensorMemory(elements, parallelism, activationBitWidth))
    val conv = Module(new Conv(inChannels, outChannels, height, width, kernelSize, stride, padding, parallelism, weightFile, biasFile))

    memory.io.write <> io.in
    memory.io.read <> conv.io.in
    io.out <> conv.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorTransfer(parallelism, activationBitWidth)))
      val out = Decoupled(new TensorTransfer(parallelism, accumulatorBitWidth))
    })

    val memory = Module(new TensorMemory(inFeatures, parallelism, activationBitWidth))
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightFile, biasFile))
    memory.io.write <> io.in
    memory.io.read <> linear.io.in
    io.out <> linear.io.out
  }

  class SoftMaxMemoryHarness(elements: Int, parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
                             outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorTransfer(parallelism, inputWidth)))
      val out = Decoupled(new TensorTransfer(parallelism, outputWidth))
    })

    val memory = Module(new TensorMemory(elements, parallelism, inputWidth))
    val softmax = Module(new SoftMax(elements, parallelism, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    memory.io.write <> io.in
    memory.io.read <> softmax.io.in
    io.out <> softmax.io.out
  }
}
