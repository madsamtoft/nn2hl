package operators

import chisel3._
import chisel3.util._
import topHelper.DataTypes._

/** Computes signed integer 2D convolution (cross-correlation, without flipping the kernel).
 *
 * Input/output tensors use:
 *   input:   [input channel][row][column]
 *   weights: [output channel][input channel][kernel row][kernel column]
 *   bias:    [output channel]
 *   output:  [output channel][row][column]
 *
 * Supports square kernels, uniform stride, symmetric zero padding, and bias.
 *
 * Inputs and weights use the globally defined activation and weight bit widths.
 * Products are accumulated with the globally defined accumulator bit width,
 * and biases use the globally defined bias bit width.
 *
 * The output remains in the accumulator domain. Activation and requantization
 * are handled separately.
 *
 * This implementation is fully combinational and does not attempt to optimize
 * multiplier usage, hardware area, or throughput.
 */
class Conv(
            inChannels: Int,
            outChannels: Int,
            height: Int,
            width: Int,
            kernelSize: Int,
            stride: Int = 1,
            padding: Int = 0
          ) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  val io = IO(new Bundle {
    val in = Input(Vec(inChannels, Vec(height, Vec(width, SInt(activationBitWidth.W)))))
    val weights = Input(Vec(outChannels, Vec(inChannels, Vec(kernelSize, Vec(kernelSize, SInt(weightBitWidth.W))))))
    val bias = Input(Vec(outChannels, SInt(biasBitWidth.W)))
    val out = Output(Vec(outChannels, Vec(outputHeight, Vec(outputWidth, SInt(accumulatorBitWidth.W)))))
  })

  for { outChannel <- 0 until outChannels; outY <- 0 until outputHeight; outX <- 0 until outputWidth } {
    val products = for {inChannel <- 0 until inChannels; kernelY <- 0 until kernelSize; kernelX <- 0 until kernelSize }
      yield {
        val inputY = outY * stride + kernelY - padding
        val inputX = outX * stride + kernelX - padding

        if (inputY >= 0 && inputY < height && inputX >= 0 && inputX < width) {
          (io.in(inChannel)(inputY)(inputX) * io.weights(outChannel)(inChannel)(kernelY)(kernelX)).pad(accumulatorBitWidth)
        } else {
          0.S(accumulatorBitWidth.W)
      }
    }

    val convolution = products.reduce(_ + _)

    io.out(outChannel)(outY)(outX) := convolution + io.bias(outChannel).pad(accumulatorBitWidth)
  }
}