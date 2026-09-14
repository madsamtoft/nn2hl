package model

case class ConvAttributes(
                           dilations: Seq[Int],
                           group: Int,
                           kernelShape: Seq[Int],
                           pads: Seq[Int],
                           strides: Seq[Int]
                         )

case class FlattenAttributes(
                              axis: Int
                            )

case class LinearAttributes(
                             alpha: Double,
                             beta: Double,
                             transB: Int
                           )

sealed trait ModelNode {
  def index: Int
  def name: String
  def nodeType: String
}

case class ConvNode(
                     index: Int,
                     name: String,
                     input: QuantizedTensor,
                     weight: ParameterRef,
                     bias: ParameterRef,
                     accumulator: AccumulatorInfo,
                     activation: Option[String],
                     requantization: RequantizationInfo,
                     output: QuantizedTensor,
                     attributes: ConvAttributes
                   ) extends ModelNode {
  override val nodeType: String = "Conv"
}

case class FlattenNode(
                        index: Int,
                        name: String,
                        input: String,
                        output: String,
                        attributes: FlattenAttributes
                      ) extends ModelNode {
  override val nodeType: String = "Flatten"
}

case class ReshapeNode(
                        index: Int,
                        name: String,
                        input: String,
                        output: String,
                        shape: Seq[Int]
                      ) extends ModelNode {
  override val nodeType: String = "Reshape"
}

case class LinearNode(
                       index: Int,
                       name: String,
                       input: QuantizedTensor,
                       weight: ParameterRef,
                       bias: ParameterRef,
                       accumulator: AccumulatorInfo,
                       activation: Option[String],
                       requantization: RequantizationInfo,
                       output: QuantizedTensor,
                       attributes: LinearAttributes
                     ) extends ModelNode {
  override val nodeType: String = "Linear"
}