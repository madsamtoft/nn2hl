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

/** One lane per output window. reduceChannels traverses all input channels;
  * otherwise each output channel reads only the matching input channel.
  * Padding is a constant fill value, not a storage or arithmetic operation.
  */
case class Window(shape: Seq[Int], outputChannels: Int, kernel: Seq[Int], strides: Seq[Int], pads: Seq[Int], dilations: Seq[Int] = Seq(1, 1), reduceChannels: Boolean = true, paddingValue: BigInt = 0) extends AccessPattern {
  require(shape.length == 3 && shape.forall(_ > 0) && outputChannels > 0)
  require(kernel.length == 2 && kernel.forall(_ > 0))
  require(strides.length == 2 && strides.forall(_ > 0))
  require(pads.length == 4 && pads.forall(_ >= 0))
  require(dilations.length == 2 && dilations.forall(_ > 0))
  require(reduceChannels || outputChannels == shape.head)
  private val effective = kernel.zip(dilations).map { case (k, d) => (k - 1) * d + 1 }
  require(shape(1) + pads(0) + pads(2) >= effective(0) && shape(2) + pads(1) + pads(3) >= effective(1))
  val elements: Int = shape.product
  val outputHeight: Int = (shape(1) + pads(0) + pads(2) - effective(0)) / strides(0) + 1
  val outputWidth: Int = (shape(2) + pads(1) + pads(3) - effective(1)) / strides(1) + 1
  val outputs: Int = outputChannels * outputHeight * outputWidth
  val taps: Int = kernel.product * (if (reduceChannels) shape.head else 1)
}
