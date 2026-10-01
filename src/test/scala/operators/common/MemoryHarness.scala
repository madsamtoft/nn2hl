package operators.common

import chisel3._
import memory._
import operators._
import interfaces.{TensorReadPort, TensorStreamIO}
import config.HardwareConfig._

object MemoryHarness {
  // Exercise the same deferred-acceptance boundary used by ModelExecutor.
  private def connectRead(memory: TensorMemory, consumer: TensorReadPort,
                          parallelism: Int, elements: Int, dataWidth: Int): Unit = {
    val request = Module(new TensorReadRequestRegister(parallelism, elements, dataWidth))
    request.io.in <> consumer
    memory.io.read <> request.io.out
  }

  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
    private val numElements = inChannels * height * width

    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    val memory = Module(new TensorMemory(numElements, parallelism, activationBitWidth))
    memory.io.clear := false.B
    memory.io.length := numElements.U
    val conv = Module(new Conv(inChannels, outChannels, height, width, kernelSize, stride, padding, parallelism, weightFile, biasFile))

    memory.io.write <> io.in
    connectRead(memory, conv.io.in, parallelism, numElements, activationBitWidth)
    io.out <> conv.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    val memory = Module(new TensorMemory(inFeatures, parallelism, activationBitWidth))
    memory.io.clear := false.B
    memory.io.length := inFeatures.U
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightFile, biasFile))
    memory.io.write <> io.in
    connectRead(memory, linear.io.in, parallelism, inFeatures, activationBitWidth)
    io.out <> linear.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             parallelism: Int, bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    private val numnumElements = inputShape.product

    val io = IO(new TensorStreamIO(parallelism, bitWidth, bitWidth))

    val memory = Module(new TensorMemory(numnumElements, parallelism, bitWidth))
    memory.io.clear := false.B
    memory.io.length := numnumElements.U
    val maxPool = Module(new MaxPool(inputShape, kernelShape, strides, pads, parallelism, bitWidth))
    memory.io.write <> io.in
    connectRead(memory, maxPool.io.in, parallelism, numnumElements, bitWidth)
    io.out <> maxPool.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, parallelism: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    private val numnumElements = inputShape.product

    val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

    val memory = Module(new TensorMemory(numnumElements, parallelism, inputWidth))
    memory.io.clear := false.B
    memory.io.length := numnumElements.U
    val softmax = Module(new Softmax(inputShape, axis, parallelism, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    memory.io.write <> io.in
    connectRead(memory, softmax.io.in, parallelism, numnumElements, inputWidth)
    io.out <> softmax.io.out
  }
}
