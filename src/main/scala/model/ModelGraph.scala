package model

import scala.collection.mutable

object ModelGraph {

  case class Result(output: HardwareStreamTensor, nodeOutputs: Seq[HardwareStreamTensor])

  private def needsInputMemory(node: ModelNode): Boolean = node match {
    case _: ConvNode | _: LinearNode | _: SoftMaxNode => true
    case _ => false
  }

  def build(model: QuantizedModel, input: HardwareStreamTensor, parallelism: Int, bufferedTensors: Int = 1): Result = {
    require(model.inputs.size == 1, "Only one model input is currently supported")
    require(model.outputs.size == 1, "Only one model output is currently supported")
    require(bufferedTensors >= 0, "Use zero to disable inter-node buffering")

    val tensors = mutable.Map[String, HardwareStreamTensor](model.inputs.head.name -> input)
    val nodeOutputs = model.nodes.map { node =>
      val source = tensors.getOrElse(node.inputTensor, throw new IllegalArgumentException(s"Tensor '${node.inputTensor}' required by '${node.name}' is not available"))
      val nodeInput = if (needsInputMemory(node)) {
        ModelBuilder.buildMemory(s"buffer_${node.name}", source)
      } else source
      val nodeOutput = ModelBuilder.build(model, node, nodeInput, parallelism)
      tensors(node.outputTensor) = nodeOutput
      nodeOutput
    }

    val outputTensor = model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    val output = tensors.getOrElse(outputTensor, throw new IllegalArgumentException(s"Model output tensor '$outputTensor' was not generated"))

    // One entry per original operator: reference-vector indexing is unchanged.
    Result(output, nodeOutputs)
  }
}
