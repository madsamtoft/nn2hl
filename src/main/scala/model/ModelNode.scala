package model

case class ConvAttributes(dilations: Seq[Int], group: Int, kernelShape: Seq[Int], pads: Seq[Int],
                          strides: Seq[Int])
case class FlattenAttributes(axis: Int)
case class LinearAttributes(alpha: Double, beta: Double, transB: Int)
case class SoftMaxAttributes(axis: Int)

sealed trait ModelNode {
  def name: String
  def nodeType: String
  def inputTensor: String
  def outputTensor: String
}

case class ConvNode(name: String, input: QuantizedTensor, weight: ParameterRef, bias: ParameterRef,
                    accumulator: AccumulatorInfo, output: String, outputShape: Seq[Int],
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

case class LinearNode(name: String, input: QuantizedTensor, weight: ParameterRef, bias: ParameterRef,
                      accumulator: AccumulatorInfo, output: String, outputShape: Seq[Int],
                      attributes: LinearAttributes) extends ModelNode {
  override val nodeType: String = "Linear"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output
}

case class ReLuNode(name: String, input: String, output: String) extends ModelNode {
  override val nodeType: String = "ReLU"
  override def inputTensor: String = input
  override def outputTensor: String = output
}

case class RequantizeNode(name: String, input: String, output: QuantizedTensor,
                          requantization: RequantizationInfo) extends ModelNode {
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

case class SoftMaxNode(name: String, input: QuantizedTensor, output: QuantizedTensor, outputShape: Seq[Int],
                       attributes: SoftMaxAttributes) extends ModelNode {
  override val nodeType = "Softmax"
  override def inputTensor = input.tensor
  override def outputTensor = output.tensor
}

case class TanhNode(name: String, input: QuantizedTensor, output: QuantizedTensor,
                    outputShape: Seq[Int]) extends ModelNode {
  override val nodeType: String = "Tanh"
  override def inputTensor: String = input.tensor
  override def outputTensor: String = output.tensor
}