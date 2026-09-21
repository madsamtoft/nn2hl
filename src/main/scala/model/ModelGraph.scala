package model

import scala.collection.mutable

object ModelGraph {

  case class Result(output: HardwareTensor, nodeOutputs: Seq[HardwareTensor])

  def build(model: QuantizedModel, input: HardwareTensor, operatorMacs: Int = 1): Result = {

    require(model.inputs.size == 1, "Only one model input is currently supported")
    require(model.outputs.size == 1, "Only one model output is currently supported")

    val tensors = mutable.Map[String, HardwareTensor](model.inputs.head.name -> input)
    val nodeOutputs = model.nodes.map { node =>
        val nodeInput = tensors.getOrElse(node.inputTensor, throw new IllegalArgumentException(
          s"Tensor '${node.inputTensor}' required by " + s"'${node.name}' is not available")
        )

        val nodeOutput = ModelBuilder.build(model, node, nodeInput, operatorMacs)
        tensors(node.outputTensor) = nodeOutput
        nodeOutput
      }

    val outputTensor = model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    val output = tensors.getOrElse(outputTensor, throw new IllegalArgumentException(
      s"Model output tensor '$outputTensor' was not generated")
    )

    Result(output, nodeOutputs)
  }
}