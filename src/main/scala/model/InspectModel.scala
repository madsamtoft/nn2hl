package model

/** Read exported metadata and integer parameters without elaborating hardware. */
object InspectModel {
  def main(args: Array[String]): Unit = {
    require(args.length == 1, "Usage: runMain model.InspectModel <model-name>")
    val model = ModelLoader.load(args(0))

    println(s"Loaded model: ${model.name}")
    model.inputs.foreach { input =>
      println(s"Input: ${input.name} ${input.shape.mkString("[", ", ", "]")}")
    }
    model.outputs.foreach { output =>
      println(s"Output: ${output.tensor.getOrElse(output.name)} ${output.shape.mkString("[", ", ", "]")}")
    }
    println(s"Graph: ${model.nodes.map(_.nodeType).mkString(" -> ")}")

    model.nodes.foreach {
      case node: ConvNode =>
        println(s"Conv ${node.name}: input scale=${node.input.scale}, zero point=${node.input.zeroPoint}")
        println(s"  Output CHW: ${node.outputShape.mkString("[", ", ", "]")}")
        println(s"  Kernel=${node.attributes.kernelShape.mkString("x")}, stride=${node.attributes.strides.mkString(",")}, padding=${node.attributes.pads.mkString(",")}")
        println(s"  Accumulator: INT${node.accumulator.bits}, scale=${node.accumulator.scale}")
      case node: RequantizeNode =>
        println(s"Requantize ${node.name}: multiplier scale=${node.requantization.scale}")
        println(s"  Output: ${node.output.bits} bits, signed=${node.output.signed}, scale=${node.output.scale}, zero point=${node.output.zeroPoint}")
      case node =>
        println(s"${node.nodeType}: ${node.inputTensor} -> ${node.outputTensor}")
    }

    model.parameters.toSeq.sortBy(_._1).foreach { case (name, parameter) =>
      println(s"Parameter $name: ${parameter.shape.mkString("[", ", ", "]")}, ${parameter.bits} bits, signed=${parameter.signed}")
      println(s"  File: ${parameter.file}")
      println(s"  Scale=${parameter.scale}, zero point=${parameter.zeroPoint}")
      println(s"  Integer values (first 16): ${parameter.values.take(16).mkString("[", ", ", "]")}")
    }
    println("Model loaded. No hardware was generated.")
  }
}
