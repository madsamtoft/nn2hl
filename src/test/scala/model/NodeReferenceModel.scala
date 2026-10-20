package model

/** Isolate existing node metadata without changing parameters or reference data. */
object NodeReferenceModel {
  def apply(model: QuantizedModel, node: ModelNode, inputShape: Seq[Int], inputWidth: Int,
            outputShape: Seq[Int], outputWidth: Int): QuantizedModel =
    new QuantizedModel(model.name, model.source, model.parameterFormat,
      Seq(ModelPort(node.inputTensor, 1 +: inputShape, s"int$inputWidth", None)),
      Seq(ModelPort(node.outputTensor, 1 +: outputShape, s"int$outputWidth", Some(node.outputTensor))),
      Seq(node), model.quantization + (node.inputTensor -> QuantizationParams(1.0, 0, s"int$inputWidth")),
      model.parameters)
}
