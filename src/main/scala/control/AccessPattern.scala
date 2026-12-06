package control

/** Elaboration-time descriptions of activation traversal; independent of operator classes. */
sealed trait AccessPattern { def elements: Int }

/** Axis-grouped or flat sweeps, optionally repeated. Broadcast repeats a scalar sweep
  * for each group of output lanes. A final flat sweep restores row-major output order.
  */
case class Sequential(shape: Seq[Int], axis: Option[Int] = None, passes: Int = 1, finalFlatPass: Boolean = false, broadcastOutputs: Option[Int] = None) extends AccessPattern {
  require(shape.nonEmpty && shape.forall(_ > 0) && passes > 0)
  require(axis.forall(a => a >= 0 && a < shape.length))
  require(broadcastOutputs.forall(_ > 0))
  require(broadcastOutputs.isEmpty || (axis.isEmpty && passes == 1 && !finalFlatPass))
  require(!finalFlatPass || (axis.nonEmpty && passes > 1))
  val elements: Int = shape.product
  val axisSize: Int = axis.map(shape(_)).getOrElse(elements)
  val innerSize: Int = axis.map(a => shape.drop(a + 1).product).getOrElse(1)
  val groups: Int = elements / axisSize
}

/** Standard undilated 2D traversal with symmetric padding on each axis. */
case class Window(inChannels: Int, outChannels: Int, height: Int, width: Int,
                  kernelHeight: Int, kernelWidth: Int, strideY: Int, strideX: Int,
                  padY: Int, padX: Int) extends AccessPattern {
  require(inChannels > 0 && outChannels > 0, "Channel counts must be positive")
  require(height > 0 && width > 0, "Input dimensions must be positive")
  require(kernelHeight > 0 && kernelWidth > 0, "Kernel size must be positive")
  require(strideY > 0 && strideX > 0, "Stride must be positive")
  require(padY >= 0 && padX >= 0, "Padding must be nonnegative")

  private val paddedHeight = height.toLong + 2L * padY
  private val paddedWidth = width.toLong + 2L * padX
  require(paddedHeight >= kernelHeight && paddedWidth >= kernelWidth,
    "Kernel must fit within the padded input")

  private def checkedInt(value: BigInt, name: String): Int = {
    require(value > 0 && value.isValidInt, s"$name exceeds the supported Int range: $value")
    value.toInt
  }

  val elements: Int = checkedInt(BigInt(inChannels) * height * width, "Input element count")
  val outputHeight: Int = checkedInt(BigInt((paddedHeight - kernelHeight) / strideY + 1), "Output height")
  val outputWidth: Int = checkedInt(BigInt((paddedWidth - kernelWidth) / strideX + 1), "Output width")
  val outputs: Int = checkedInt(BigInt(outChannels) * outputHeight * outputWidth, "Output element count")
  val taps: Int = checkedInt(BigInt(inChannels) * kernelHeight * kernelWidth, "Taps per window")
}

object Window {
  def apply(inChannels: Int, outChannels: Int, height: Int, width: Int,
            kernelSize: Int, stride: Int, padding: Int): Window =
    Window(inChannels, outChannels, height, width, kernelSize, kernelSize, stride, stride, padding, padding)
}

/** Per-channel 2D pooling; supports rectangular kernels and asymmetric padding. */
case class PoolWindow(shape: Seq[Int], kernel: Seq[Int], strides: Seq[Int], pads: Seq[Int], bitWidth: Int) extends AccessPattern {
  require(shape.length == 3 && shape.forall(_ > 0))
  require(kernel.length == 2 && kernel.forall(_ > 0))
  require(strides.length == 2 && strides.forall(_ > 0))
  require(pads.length == 4 && pads.forall(_ >= 0))
  require(bitWidth > 0)
  private val paddedHeight = shape(1).toLong + pads(0) + pads(2)
  private val paddedWidth = shape(2).toLong + pads(1) + pads(3)
  require(paddedHeight >= kernel(0) && paddedWidth >= kernel(1))
  private def checked(value: BigInt): Int = {
    require(value > 0 && value.isValidInt, s"Pooling size exceeds Int range: $value")
    value.toInt
  }
  val channels: Int = shape.head
  val elements: Int = checked(shape.map(BigInt(_)).product)
  val outputHeight: Int = checked(BigInt((paddedHeight - kernel(0)) / strides(0) + 1))
  val outputWidth: Int = checked(BigInt((paddedWidth - kernel(1)) / strides(1) + 1))
  val outputs: Int = checked(BigInt(channels) * outputHeight * outputWidth)
  val taps: Int = checked(BigInt(kernel(0)) * kernel(1))
}
