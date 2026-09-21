package testHelper

import chisel3._
import chiseltest._
import org.scalatest.Assertions.fail
import model._
import java.nio.file.{Path, Paths}

object TestUtils {

  case class QuantizedFormat(bits: Int, signed: Boolean)

  case class TensorInfo(shape: Seq[Int], bits: Int, signed: Boolean)

  def tensorInfo(model: QuantizedModel, tensorName: String): TensorInfo = {
    model.inputs.find(_.name == tensorName) match {
      case Some(input) =>
        require(input.shape.nonEmpty && input.shape.head == 1, s"Expected batch size 1 for model input '$tensorName', got " + input.shape.mkString("[", ", ", "]"))
        val quantization = model.quantization.getOrElse(tensorName, throw new IllegalArgumentException(s"No quantization information for tensor '$tensorName'"))
        val (bits, signed) =
          quantization.dataType.toLowerCase match {
            case "int8"   => (8, true)
            case "uint8"  => (8, false)
            case "int16"  => (16, true)
            case "uint16" => (16, false)
            case "int32"  => (32, true)
            case "uint32" => (32, false)
            case other => throw new IllegalArgumentException(s"Unsupported quantized type '$other' for tensor '$tensorName'")
          }
        TensorInfo(input.shape.tail, bits, signed)

      case None =>
        val producer = model.nodes.find(_.outputTensor == tensorName).getOrElse(
          throw new IllegalArgumentException(s"No producer found for tensor '$tensorName' in model '${model.name}'")
        )
        nodeOutputInfo(model, producer)
    }
  }

  def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case other => throw new IllegalArgumentException(s"Unsupported tensor type: ${other.getClass.getSimpleName}")
    }

  def pokeElements(data: Data, values: Seq[BigInt]): Unit = {
    val elements = getElements(data)
    require(elements.length == values.length, s"Expected ${elements.length} values, got ${values.length}")
    elements.zip(values).foreach { case (element, value) => element.poke(value.S) }
  }

  def expectElements(data: Data, values: Seq[BigInt], clue: String = ""): Unit = {
    val elements = getElements(data)
    require(elements.length == values.length, s"Expected ${elements.length} values, got ${values.length}")

    val mismatches = elements.zip(values).zipWithIndex.flatMap {
      case ((element, expected), index) =>
        val actual = element.peek().litValue
        if (actual != expected)
          Some((index, actual, expected))
        else
          None
    }

    if (mismatches.nonEmpty) {
      val maxDisplayed = 20
      val details = mismatches.take(maxDisplayed).map { case (index, actual, expected) =>
        s"output[$index]: actual=$actual, expected=$expected"
      }.mkString("\n")

      val remaining = mismatches.length - maxDisplayed

      val extra = if (remaining > 0)
          s"\n... and $remaining more mismatches"
        else
          ""

      fail(
        s"""$clue
          |${mismatches.length}/${values.length} elements mismatched:
          |$details$extra""".stripMargin
      )
    }
  }

  def findNodeOfType[T](model: QuantizedModel, description: String)(select: PartialFunction[ModelNode, T]): T =
    model.nodes.collectFirst(select).getOrElse(
      throw new IllegalArgumentException(s"$description not found in model '${model.name}'")
    )

  def findNode(model: QuantizedModel, name: String): ModelNode =
    model.nodes.find(_.name == name).getOrElse(
      throw new IllegalArgumentException(s"Node '$name' not found in model '${model.name}'")
    )

  def findRequantizeAfter(model: QuantizedModel, startTensor: String): RequantizeNode = {
    def findNext(tensor: String, visited: Set[String]): RequantizeNode = {
      require(!visited.contains(tensor), s"Cycle detected while searching for requantization after '$startTensor'")

      val consumers = model.nodes.filter(_.inputTensor == tensor)
      require(consumers.length == 1, s"Expected exactly one consumer of '$tensor', found ${consumers.length}")

      consumers.head match {
        case node: RequantizeNode => node
        case node => findNext(node.outputTensor, visited + tensor)
      }
    }

    findNext(startTensor, Set.empty)
  }

  def inputFormat(model: QuantizedModel): QuantizedFormat = {
    val info = tensorInfo(model, model.inputs.head.name)
    QuantizedFormat(info.bits, info.signed)
  }

  def outputFormat(model: QuantizedModel): QuantizedFormat = {
    val outputTensor = model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    val info = tensorInfo(model, outputTensor)
    QuantizedFormat(info.bits, info.signed)
  }

  def nodeInputInfo (model: QuantizedModel, node: ModelNode): TensorInfo =
    tensorInfo(model, node.inputTensor)

  def nodeOutputInfo(model: QuantizedModel, node: ModelNode): TensorInfo = {
    val input = nodeInputInfo(model, node)

    node match {
      case node: ConvNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case _: ReLuNode => input
      case node: RequantizeNode => TensorInfo(input.shape, node.output.bits, node.output.signed)
      case node: FlattenNode => TensorInfo(node.outputShape, input.bits, input.signed)
      case node: LinearNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case node: ReshapeNode =>
        require(input.shape.product == node.shape.product, s"Reshape '${node.name}' changes element count from " + s"${input.shape.product} to ${node.shape.product}")
        TensorInfo(node.shape, input.bits, input.signed)
      case node: TanhNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case other => throw new IllegalArgumentException(s"Unsupported node type '${other.nodeType}'")
    }
  }

  def nodeVectorDirectory(modelName: String, node: ModelNode): Path = {
    val directoryName = node.name.replaceAll("[^A-Za-z0-9._-]+", "_").stripPrefix("_").stripSuffix("_")
    Paths.get("verification", "vectors", modelName, "nodes", directoryName)
  }

  def expectedCycles(model: QuantizedModel, node: ModelNode, macCount: Int = 1): Long = {
    val inputInfo = nodeInputInfo(model, node)
    val outputInfo = nodeOutputInfo(model, node)
    node match {
      case conv: ConvNode =>
        require(macCount > 0, s"MAC count must be positive, got $macCount")
        val inChannels = inputInfo.shape(0).toLong
        val totalOutputs = outputInfo.shape.product.toLong
        val kernelHeight = conv.attributes.kernelShape(0).toLong
        val kernelWidth = conv.attributes.kernelShape(1).toLong
        val macCycles = inChannels * kernelHeight * kernelWidth
        val outputBatches =  (totalOutputs + macCount - 1L) / macCount
        1L + outputBatches * (macCycles + 2L)
      case linear: LinearNode =>
        val inFeatures = inputInfo.shape.head.toLong
        val outFeatures = outputInfo.shape.head.toLong
        val outputBatches = (outFeatures + macCount - 1L) / macCount
        1L + outputBatches * (inFeatures + 2L)
      // Remaining operators are combinational
      case _ => 0L
    }
  }

  def timeoutCycles(model: QuantizedModel, node: ModelNode, macCount: Int = 1): Long = {
    val expected = expectedCycles(model, node, macCount)
    if (expected == 0) {
      1L
    } else {
      // 50% safety margin, with at least 100 extra cycles
      expected + math.max(expected / 2L, 100L)
    }
  }

  def expectedModelCycles(model: QuantizedModel, operatorMacs: Int = 1): Long =
    model.nodes.map(node => expectedCycles(model, node, operatorMacs)).sum

  def timeoutModelCycles(model: QuantizedModel, operatorMacs: Int = 1): Long = {
    val expected = expectedModelCycles(model, operatorMacs)
    expected + math.max(expected / 2L, 100L)
  }

  def wrapSigned(value: BigInt, bits: Int): BigInt = {
    val modulus = BigInt(1) << bits
    val wrapped = ((value % modulus) + modulus) % modulus

    if (wrapped.testBit(bits - 1))
      wrapped - modulus
    else
      wrapped
  }
}