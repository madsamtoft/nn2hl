package model

class QuantizedModel private[model] (
                                      val name: String,
                                      val source: String,
                                      val parameterFormat: ParameterFormat,
                                      val inputs: Seq[ModelIO],
                                      val outputs: Seq[ModelIO],
                                      val nodes: Seq[ModelNode],
                                      val quantization: Map[String, QuantizationInfo],
                                      val parameters: Map[String, QuantizedParameter]
                                    ) {

  def parameter(name: String): QuantizedParameter =
    parameters.getOrElse(
      name,
      throw new IllegalArgumentException(
        s"Parameter '$name' not found in model '${this.name}'"
      )
    )

  def node(index: Int): ModelNode =
    nodes.find(_.index == index).getOrElse(
      throw new IllegalArgumentException(
        s"Node $index not found in model '$name'"
      )
    )
}