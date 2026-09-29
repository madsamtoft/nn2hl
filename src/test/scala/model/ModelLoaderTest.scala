package model

import java.nio.file.{Files, Paths}
import scala.sys.process._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ModelLoaderTest extends AnyFlatSpec with Matchers {
  behavior of "ModelLoader"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  val baseModelName = modelName.stripSuffix("_int8")

  val modelPath = Paths.get("artifacts", modelName, "model.json")

  if (!Files.exists(modelPath)) {
    val result = Process(Seq("make", "all", s"MODEL=$baseModelName", "QAT=1")).!
    require(result == 0, s"Failed to generate model '$baseModelName'")
  }

  private val model = ModelLoader.load(modelName)

  it should "load and print the imported model data" in {
    model.nodes should not be empty

    model.parameters.foreach { case (_, parameter) =>
      parameter.values.length shouldBe parameter.shape.product
    }

    // ========================================================================
    // Model
    // ========================================================================

    println(s"\n================ MODEL ================")
    println(s"Name:   ${model.name}")
    println(s"Source: ${model.source}")

    println(s"\nParameter format:")
    println(s"  Encoding:        ${model.parameterFormat.encoding}")
    println(s"  Values per line: ${model.parameterFormat.valuesPerLine}")

    // ========================================================================
    // Inputs
    // ========================================================================

    println(s"\n================ INPUTS ================")

    model.inputs.foreach { input =>
      println(s"Name:   ${input.name}")
      println(s"Shape:  ${input.shape.mkString("[", ", ", "]")}")
      println(s"Type:   ${input.dataType}")
      println(s"Tensor: ${input.tensor.getOrElse("-")}")
    }

    // ========================================================================
    // Outputs
    // ========================================================================

    println(s"\n================ OUTPUTS ================")

    model.outputs.foreach { output =>
      println(s"Name:   ${output.name}")
      println(s"Shape:  ${output.shape.mkString("[", ", ", "]")}")
      println(s"Type:   ${output.dataType}")
      println(s"Tensor: ${output.tensor.getOrElse("-")}")
    }

    // ========================================================================
    // Graph
    // ========================================================================

    println(s"\n================ GRAPH ================")

    model.nodes.zipWithIndex.foreach {
      case (node, index) =>
        node match {
          // Conv
          case node: ConvNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:          ${node.name}")

            println(s"Input tensor:  ${node.input.tensor}")
            println(s"Input type:    ${node.input.dataType}")
            println(s"Input bits:    ${node.input.bits}")
            println(s"Input signed:  ${node.input.signed}")
            println(s"Input scale:   ${node.input.scale}")
            println(s"Input zero pt: ${node.input.zeroPoint}")

            println(s"Weight:        ${node.weight.name}")
            println(s"Weight file:   ${node.weight.file}")
            println(s"Weight shape:  ${node.weight.shape.mkString("[", ", ", "]")}")
            println(s"Weight bits:   ${node.weight.bits}")
            println(s"Weight scale:  ${node.weight.scale}")

            println(s"Bias:          ${node.bias.name}")
            println(s"Bias file:     ${node.bias.file}")
            println(s"Bias shape:    ${node.bias.shape.mkString("[", ", ", "]")}")
            println(s"Bias bits:     ${node.bias.bits}")
            println(s"Bias scale:    ${node.bias.scale}")

            println(s"Accumulator:")
            println(s"  Type:        ${node.accumulator.dataType}")
            println(s"  Bits:        ${node.accumulator.bits}")
            println(s"  Signed:      ${node.accumulator.signed}")
            println(s"  Scale:       ${node.accumulator.scale}")

            println(s"Output tensor: ${node.output}")

            println(s"Kernel:        ${node.attributes.kernelShape.mkString("[", ", ", "]")}")
            println(s"Stride:        ${node.attributes.strides.mkString("[", ", ", "]")}")
            println(s"Padding:       ${node.attributes.pads.mkString("[", ", ", "]")}")
            println(s"Dilation:      ${node.attributes.dilations.mkString("[", ", ", "]")}")
            println(s"Groups:        ${node.attributes.group}")

            // ReLU
          case node: ReLUNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:   ${node.name}")
            println(s"Input:  ${node.input}")
            println(s"Output: ${node.output}")

            // Requantize
          case node: RequantizeNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:          ${node.name}")
            println(s"Input tensor:  ${node.input}")
            println(s"Output tensor: ${node.output.tensor}")
            println(s"Output type:   ${node.output.dataType}")
            println(s"Output bits:   ${node.output.bits}")
            println(s"Output signed: ${node.output.signed}")
            println(s"Output scale:  ${node.output.scale}")
            println(s"Output zero pt:${node.output.zeroPoint}")
            println(s"Requant scale: ${node.requantization.scale}")

            // Flatten
          case node: FlattenNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:   ${node.name}")
            println(s"Input:  ${node.input}")
            println(s"Output: ${node.output}")
            println(s"Axis:   ${node.attributes.axis}")

            // Reshape
          case node: ReshapeNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:           ${node.name}")
            println(s"Input:          ${node.input}")
            println(s"Output:         ${node.output}")
            println(s"ONNX Shape:     ${node.targetShape.mkString("[", ", ", "]")}")
            println(s"Inferred Shape: ${node.outputShape.mkString("[", ", ", "]")}")
            println(s"Allow zero:     ${node.allowZero}")

            // Linear
          case node: LinearNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:          ${node.name}")

            println(s"Input tensor:  ${node.input.tensor}")
            println(s"Input type:    ${node.input.dataType}")
            println(s"Input bits:    ${node.input.bits}")
            println(s"Input signed:  ${node.input.signed}")
            println(s"Input scale:   ${node.input.scale}")
            println(s"Input zero pt: ${node.input.zeroPoint}")

            println(s"Weight:        ${node.weight.name}")
            println(s"Weight file:   ${node.weight.file}")
            println(s"Weight shape:  ${node.weight.shape.mkString("[", ", ", "]")}")
            println(s"Weight bits:   ${node.weight.bits}")
            println(s"Weight scale:  ${node.weight.scale}")

            println(s"Bias:          ${node.bias.name}")
            println(s"Bias file:     ${node.bias.file}")
            println(s"Bias shape:    ${node.bias.shape.mkString("[", ", ", "]")}")
            println(s"Bias bits:     ${node.bias.bits}")
            println(s"Bias scale:    ${node.bias.scale}")

            println(s"Accumulator:")
            println(s"  Type:        ${node.accumulator.dataType}")
            println(s"  Bits:        ${node.accumulator.bits}")
            println(s"  Signed:      ${node.accumulator.signed}")
            println(s"  Scale:       ${node.accumulator.scale}")

            println(s"Output tensor: ${node.output}")

            println(s"Alpha:         ${node.attributes.alpha}")
            println(s"Beta:          ${node.attributes.beta}")
            println(s"TransB:        ${node.attributes.transB}")

            // SoftMax
          case node: SoftmaxNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:          ${node.name}")

            println(s"Input tensor:  ${node.input.tensor}")
            println(s"Input type:    ${node.input.dataType}")
            println(s"Input bits:    ${node.input.bits}")
            println(s"Input signed:  ${node.input.signed}")
            println(s"Input scale:   ${node.input.scale}")
            println(s"Input zero pt: ${node.input.zeroPoint}")

            println(s"Output tensor: ${node.output.tensor}")
            println(s"Output type:   ${node.output.dataType}")
            println(s"Output bits:   ${node.output.bits}")
            println(s"Output signed: ${node.output.signed}")
            println(s"Output scale:  ${node.output.scale}")
            println(s"Output zero pt:${node.output.zeroPoint}")

            println(s"Output shape:  ${node.outputShape.mkString("[", ", ", "]")}")
            println(s"Axis:          ${node.attributes.axis}")

            // Tanh
          case node: TanhNode =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name:          ${node.name}")

            println(s"Input tensor:  ${node.input.tensor}")
            println(s"Input type:    ${node.input.dataType}")
            println(s"Input bits:    ${node.input.bits}")
            println(s"Input signed:  ${node.input.signed}")
            println(s"Input scale:   ${node.input.scale}")
            println(s"Input zero pt: ${node.input.zeroPoint}")

            println(s"Output tensor: ${node.output.tensor}")
            println(s"Output type:   ${node.output.dataType}")
            println(s"Output bits:   ${node.output.bits}")
            println(s"Output signed: ${node.output.signed}")
            println(s"Output scale:  ${node.output.scale}")
            println(s"Output zero pt:${node.output.zeroPoint}")

            println(s"Output shape:  ${node.outputShape.mkString("[", ", ", "]")}")

          // TODO: Not implemented node operators
          case node =>
            println(s"\n--- Node $index: ${node.nodeType} ---")
            println(s"Name: ${node.name}")
            println("Node operator not implemented")
        }
    }

    // ========================================================================
    // Quantization
    // ========================================================================

    println(s"\n================ QUANTIZATION ================")

    model.quantization.foreach { case (name, quantization) =>
      println(s"\n$name")
      println(s"  Type:       ${quantization.dataType}")
      println(s"  Scale:      ${quantization.scale}")
      println(s"  Zero point: ${quantization.zeroPoint}")
    }

    // ========================================================================
    // Parameters
    // ========================================================================

    println(s"\n================ PARAMETERS ================")

    model.parameters.foreach { case (name, parameter) =>
      println(s"\n--- $name ---")
      println(s"File:       ${parameter.file}")
      println(s"Shape:      ${parameter.shape.mkString("[", ", ", "]")}")
      println(s"Bits:       ${parameter.bits}")
      println(s"Signed:     ${parameter.signed}")
      println(s"Scale:      ${parameter.scale}")
      println(s"Zero point: ${parameter.zeroPoint}")
      println(s"Elements:   ${parameter.values.length}")

      parameter.values
        .take(32)
        .zipWithIndex
        .foreach { case (value, index) =>
          println(f"[$index%6d] = $value")
        }

      if (parameter.values.length > 32)
        println(s"... ${parameter.values.length - 32} more values")

      parameter.values.length shouldBe parameter.shape.product
    }
  }
}