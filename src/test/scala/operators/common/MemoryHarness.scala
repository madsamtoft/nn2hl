package operators.common

import chisel3._
import memory._
import operators._
import interfaces.{TraversalStreamPort, TensorStreamPort, TensorStreamIO}
import control.{AccessPattern, PipelineControl, Sequential, Window}
import config.HardwareConfig._

object MemoryHarness {
  // Standalone operators get the same request/response boundary as ModelExecutor.
  // Keep storage until computation (not merely its input traversal) has finished.
  private def connectRead(memory: TensorMemory, consumer: TraversalStreamPort, output: TensorStreamPort, pattern: AccessPattern, parallelism: Int, elements: Int, dataWidth: Int): Unit = {
    val pipeline = Module(new PipelineControl(Seq(pattern), parallelism, elements, dataWidth))
    val running = RegInit(false.B)
    pipeline.io.start := !running && memory.io.write.fire
    pipeline.io.selection := 0.U
    pipeline.io.sourceIsB := false.B
    when(pipeline.io.start) { running := true.B }
    consumer <> pipeline.io.out
    memory.io.read <> pipeline.io.memory
    memory.io.read.release := output.fire && output.bits.last
    when(output.fire && output.bits.last) {
      assert(!pipeline.io.busy, "Input traversal must drain before releasing storage")
      running := false.B
    }
  }

  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
    private val numElements = inChannels * height * width

    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    val memory = Module(new TensorMemory(numElements, parallelism, activationBitWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := numElements.U)
    val conv = Module(new Conv(inChannels, outChannels, height, width, kernelSize, stride, padding, parallelism, weightFile, biasFile))

    memory.io.write <> io.in
    connectRead(memory, conv.io.in, conv.io.out, Window(Seq(inChannels, height, width), outChannels, Seq(kernelSize, kernelSize), Seq(stride, stride), Seq.fill(4)(padding)), parallelism, numElements, activationBitWidth)
    io.out <> conv.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    val memory = Module(new TensorMemory(inFeatures, parallelism, activationBitWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := inFeatures.U)
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightFile, biasFile))
    memory.io.write <> io.in
    connectRead(memory, linear.io.in, linear.io.out, Sequential(Seq(inFeatures), broadcastOutputs = Some(outFeatures)), parallelism, inFeatures, activationBitWidth)
    io.out <> linear.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             parallelism: Int, bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    private val inputElements = inputShape.product

    val io = IO(new TensorStreamIO(parallelism, bitWidth, bitWidth))

    val memory = Module(new TensorMemory(inputElements, parallelism, bitWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := inputElements.U)
    val maxPool = Module(new MaxPool(inputShape, kernelShape, strides, pads, parallelism, bitWidth))
    memory.io.write <> io.in
    connectRead(memory, maxPool.io.in, maxPool.io.out, Window(inputShape, inputShape.head, kernelShape, strides, pads, reduceChannels = false, paddingValue = -(BigInt(1) << (bitWidth - 1))), parallelism, inputElements, bitWidth)
    io.out <> maxPool.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, parallelism: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    private val inputElements = inputShape.product

    val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

    val memory = Module(new TensorMemory(inputElements, parallelism, inputWidth))
    memory.io.clear := false.B
    memory.io.length.foreach(_ := inputElements.U)
    val softmax = Module(new Softmax(inputShape, axis, parallelism, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    memory.io.write <> io.in
    connectRead(memory, softmax.io.in, softmax.io.out, Sequential(inputShape, axis = Some(axis), passes = 3, finalFlatPass = true), parallelism, inputElements, inputWidth)
    io.out <> softmax.io.out
  }
}
