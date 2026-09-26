package operators.common

import chisel3._
import chisel3.util._
import memory._
import operators._
import stream.TensorBeat
import config.HardwareConfig._

object MemoryHarness {
  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
    private val elements = inChannels * height * width

    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorBeat(parallelism, activationBitWidth)))
      val out = Decoupled(new TensorBeat(parallelism, accumulatorBitWidth))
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
      val in = Flipped(Decoupled(new TensorBeat(parallelism, activationBitWidth)))
      val out = Decoupled(new TensorBeat(parallelism, accumulatorBitWidth))
    })

    val memory = Module(new TensorMemory(inFeatures, parallelism, activationBitWidth))
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightFile, biasFile))
    memory.io.write <> io.in
    memory.io.read <> linear.io.in
    io.out <> linear.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             parallelism: Int, bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    private val numElements = inputShape.product

    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorBeat(parallelism, bitWidth)))
      val out = Decoupled(new TensorBeat(parallelism, bitWidth))
    })

    val memory = Module(new TensorMemory(numElements, parallelism, bitWidth))
    val maxPool = Module(new MaxPool(inputShape, kernelShape, strides, pads, parallelism, bitWidth))
    memory.io.write <> io.in
    memory.io.read <> maxPool.io.in
    io.out <> maxPool.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, parallelism: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    private val numElements = inputShape.product

    val io = IO(new Bundle {
      val in = Flipped(Decoupled(new TensorBeat(parallelism, inputWidth)))
      val out = Decoupled(new TensorBeat(parallelism, outputWidth))
    })

    val memory = Module(new TensorMemory(numElements, parallelism, inputWidth))
    val softmax = Module(new Softmax(inputShape, axis, parallelism, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    memory.io.write <> io.in
    memory.io.read <> softmax.io.in
    io.out <> softmax.io.out
  }
}
