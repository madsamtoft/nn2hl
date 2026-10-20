package operators

import chisel3._
import config.NumericalPrecision
import config.HardwareConfig._
import control._
import interfaces._
import testutil.OperatorStorage

object MemoryHarness {
  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, weightFile: String, biasFile: String) extends Module {
    val io = IO(new TensorStreamIO(1, activationBitWidth, accumulatorBitWidth))

    val pattern = Window(inChannels, outChannels, height, width, kernelSize, stride, padding)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, activationBitWidth, accumulatorBitWidth))
    val conv = Module(new generator.StoredConv(inChannels, outChannels, height, width, kernelSize, stride, padding, weightFile, biasFile))

    storage.io.in <> io.in
    val taps = Wire(new TraversalStreamPort(1, activationBitWidth))
    val results = Wire(new TensorStreamPort(1, accumulatorBitWidth))
    conv.io.in <> taps
    results <> conv.io.out
    storage.io.taps <> taps
    storage.io.results <> results
    io.out <> storage.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new TensorStreamIO(1, activationBitWidth, accumulatorBitWidth))

    val storage = Module(new OperatorStorage(Sequential(Seq(inFeatures), broadcastOutputs = Some(outFeatures)), outFeatures, activationBitWidth, accumulatorBitWidth))
    val linear = Module(new generator.StoredLinear(inFeatures, outFeatures, weightFile, biasFile))
    storage.io.in <> io.in
    linear.io.in <> storage.io.taps
    storage.io.results <> linear.io.out
    io.out <> storage.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    val io = IO(new TensorStreamIO(1, bitWidth, bitWidth))

    val pattern = PoolWindow(inputShape, kernelShape, strides, pads, bitWidth)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, bitWidth, bitWidth))
    val maxPool = Module(new MaxPool(bitWidth))
    storage.io.in <> io.in
    maxPool.io.in <> storage.io.taps
    storage.io.results <> maxPool.io.out
    io.out <> storage.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int,
                             fractionalBits: Int = NumericalPrecision.Default.softmaxFractionalBits) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

    val storage = Module(new OperatorStorage(Sequential(inputShape, axis = Some(axis), passes = 3, finalFlatPass = true), inputShape.product, inputWidth, outputWidth))
    val softmax = Module(new Softmax(inputShape, axis, 1, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    storage.io.in <> io.in
    softmax.io.in <> storage.io.taps
    storage.io.results <> softmax.io.out
    io.out <> storage.io.out
  }
}
