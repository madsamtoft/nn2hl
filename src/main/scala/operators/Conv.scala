package operators

import chisel3._
import chisel3.util._

/** Computes signed 2D convolution (cross-correlation, without flipping the kernel).
 *
 * Input/output tensors use:
 *   input:   [input channel][row][column]
 *   weights: [output channel][input channel][kernel row][kernel column]
 *   output:  [output channel][row][column]
 *
 * Supports square kernels, uniform stride, symmetric zero padding, and bias.
 *
 * This implementation is fully combinational and does not attempt to optimize
 * multiplier usage, hardware area, or throughput.
 */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int,
            bitWidth: Int, stride: Int = 1, padding: Int = 0, biasWidth: Int = 32) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(bitWidth > 0 && biasWidth > 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1
  private val terms = inChannels * kernelSize * kernelSize

  val resultWidth = math.max(2 * bitWidth + log2Ceil(terms), biasWidth) + 1

  val io = IO(new Bundle {
    val in = Input(Vec(inChannels, Vec(height, Vec(width, SInt(bitWidth.W)))))
    val weights = Input(Vec(outChannels, Vec(inChannels, Vec(kernelSize, Vec(kernelSize, SInt(bitWidth.W))))))
    val bias = Input(Vec(outChannels, SInt(biasWidth.W)))
    val out = Output(Vec(outChannels, Vec(outputHeight,Vec(outputWidth, SInt(resultWidth.W)))))
  })

  for {
    outChannel <- 0 until outChannels
    outY <- 0 until outputHeight
    outX <- 0 until outputWidth
  } {

    val products = for {
      inChannel <- 0 until inChannels
      kernelY <- 0 until kernelSize
      kernelX <- 0 until kernelSize
    } yield {

      val inputY = outY * stride + kernelY - padding

      val inputX = outX * stride + kernelX - padding

      if (inputY >= 0 && inputY < height && inputX >= 0 && inputX < width) {
        (io.in(inChannel)(inputY)(inputX) * io.weights(outChannel)(inChannel)(kernelY)(kernelX)).pad(resultWidth)
      } else {
        0.S(resultWidth.W)
      }
    }

    val convolution = products.reduce(_ + _)

    io.out(outChannel)(outY)(outX) := convolution + io.bias(outChannel).pad(resultWidth)
  }
}