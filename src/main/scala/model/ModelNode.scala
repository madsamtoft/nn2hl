package model

case class ConvAttributes(dilations: Seq[Int], group: Int, kernelShape: Seq[Int], pads: Seq[Int],
                          strides: Seq[Int])
case class FlattenAttributes(axis: Int)
case class LinearAttributes(alpha: Double, beta: Double, transB: Int)
case class MaxPoolAttributes(kernelShape: Seq[Int], pads: Seq[Int], strides: Seq[Int])
case class SoftmaxAttributes(axis: Int)

sealed trait ModelNode {
  def name: String
  def nodeType: String
  def inputTensor: String
  def inputTensors: Seq[String] = Seq(inputTensor)
  def outputTensor: String
}

case class ConvNode(name: String, input: QuantizedTensorSpec, weight: ParameterSpec, bias: ParameterSpec,
                    accumulator: AccumulatorSpec, output: String, outputShape: Seq[Int],
                    attributes: ConvAttributes) extends ModelNode {
  override val nodeType: String = "Conv"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output
}

case class FlattenNode(name: String, input: String, output: String, outputShape: Seq[Int],
                       attributes: FlattenAttributes) extends ModelNode {
  override val nodeType: String = "Flatten"
  override def inputTensor: String = input
  override def outputTensor: String = output
}

case class LinearNode(name: String, input: QuantizedTensorSpec, weight: ParameterSpec, bias: ParameterSpec,
                      accumulator: AccumulatorSpec, output: String, outputShape: Seq[Int],
                      attributes: LinearAttributes) extends ModelNode {
  override val nodeType: String = "Linear"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output
}

case class MaxPoolNode(name: String, input: QuantizedTensorSpec, output: QuantizedTensorSpec, outputShape: Seq[Int],
                       attributes: MaxPoolAttributes) extends ModelNode {
  override val nodeType: String = "MaxPool"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output.tensor
}

case class ReLUNode(name: String, input: String, output: String) extends ModelNode {
  override val nodeType: String = "ReLU"
  override def inputTensor: String = input
  override def outputTensor: String = output
}

case class RequantizeNode(name: String, input: String, output: QuantizedTensorSpec,
                          requantization: RequantizationParams, inputZeroPoint: Int = 0) extends ModelNode {
  override val nodeType: String = "Requantize"
  override def inputTensor: String = input
  override def outputTensor: String = output.tensor
}

case class ReshapeNode(name: String, input: String, output: String,
                       targetShape: Seq[Int], outputShape: Seq[Int], allowZero: Int) extends ModelNode {
  override val nodeType: String = "Reshape"
  override def inputTensor: String = input
  override def outputTensor: String = output
}

case class SoftmaxNode(name: String, input: QuantizedTensorSpec, output: QuantizedTensorSpec, outputShape: Seq[Int],
                       attributes: SoftmaxAttributes) extends ModelNode {
  override val nodeType = "Softmax"
  override def inputTensor = input.tensor
  override def outputTensor = output.tensor
}

case class TanhNode(name: String, input: QuantizedTensorSpec, output: QuantizedTensorSpec,
                    outputShape: Seq[Int]) extends ModelNode {
  override val nodeType: String = "Tanh"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output.tensor
}

case class AddNode(name: String, input1: QuantizedTensorSpec, input2: QuantizedTensorSpec,
                   output: QuantizedTensorSpec, outputShape: Seq[Int], activation: Option[String] = None) extends ModelNode {
  Seq(input1, input2, output).foreach { spec =>
    require(spec.signed && Set(8, 16, 32).contains(spec.bits) && spec.dataType == s"int${spec.bits}",
      s"$name: Add requires signed INT8/16/32 formats")
    require(spec.scale > 0 && spec.scale.isFinite, s"$name: Add scale must be finite and positive")
    require(BigInt(spec.zeroPoint) >= -(BigInt(1) << (spec.bits - 1)) &&
      BigInt(spec.zeroPoint) < (BigInt(1) << (spec.bits - 1)), s"$name: Add zero point is out of range")
  }
  require(activation.forall(_.equalsIgnoreCase("relu")), s"$name: unsupported Add activation")
  override val nodeType: String = "Add"
  override def inputTensor: String = input1.tensor
  override def inputTensors: Seq[String] = Seq(input1.tensor, input2.tensor)
  override def outputTensor: String = output.tensor
}
