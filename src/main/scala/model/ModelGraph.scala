package model

import scala.collection.mutable

object ModelGraph {

  case class Result(output: HardwareTensor, nodeOutputs: Seq[HardwareTensor])

  private def needsInputBuffer(node: ModelNode, bufferedTensors: Int): Boolean = node match {
    // Conv/Linear own two RAM input banks; an extra FIFO duplicates storage.
    case _: SoftMaxNode => bufferedTensors > 0
    case _ => false
  }

  def build(model: QuantizedModel, input: HardwareTensor, parallelism: Int, bufferedTensors: Int = 1): Result = {
    require(model.inputs.size == 1, "Only one model input is currently supported")
    require(model.outputs.size == 1, "Only one model output is currently supported")
    require(bufferedTensors >= 0, "Use zero to disable inter-node buffering")

    val tensors = mutable.Map[String, HardwareTensor](model.inputs.head.name -> input)
    val nodeOutputs = model.nodes.map { node =>
      val source = tensors.getOrElse(node.inputTensor, throw new IllegalArgumentException(s"Tensor '${node.inputTensor}' required by '${node.name}' is not available"))
      val nodeInput = if (needsInputBuffer(node, bufferedTensors)) ModelBuilder.buildMemory(s"buffer_${node.name}", source, bufferedTensors) else source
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
