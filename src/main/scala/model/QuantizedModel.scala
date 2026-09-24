package model

class QuantizedModel private[model] (val name: String, val source: String, val parameterFormat: ParameterFormat,
                                     val inputs: Seq[ModelPort], val outputs: Seq[ModelPort], val nodes: Seq[ModelNode],
                                     val quantization: Map[String, QuantizationParams], val parameters: Map[String, ParameterData]) {

  def parameter(name: String): ParameterData =
    parameters.getOrElse(name, throw new IllegalArgumentException(s"Parameter '$name' not found in model '${this.name}'"))
}