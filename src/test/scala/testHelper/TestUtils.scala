package testHelper

import chisel3._
import chiseltest._
import model._

object TestUtils {

  case class QuantizedFormat(bits: Int, signed: Boolean)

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

    elements.zip(values).zipWithIndex.foreach { case ((element, value), index) =>
      element.expect(value.S, s"$clue output[$index]")
    }
  }

  def findNode[T](model: QuantizedModel, description: String)(select: PartialFunction[ModelNode, T]): T =
    model.nodes.collectFirst(select).getOrElse(
      throw new IllegalArgumentException(s"$description not found in model '${model.name}'"
    )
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
    val inputName = model.inputs.head.name

    model.nodes.find(_.inputTensor == inputName) match {
      case Some(node: ConvNode) => QuantizedFormat(node.input.bits, node.input.signed)
      case Some(node: LinearNode) => QuantizedFormat(node.input.bits, node.input.signed)
      case Some(other) => throw new IllegalArgumentException(s"Cannot determine model input representation from ${other.nodeType}")
      case None => throw new IllegalArgumentException(s"No node consumes model input '$inputName'")
    }
  }

  def outputFormat(model: QuantizedModel): QuantizedFormat = {
    val outputName = model.outputs.head.tensor.getOrElse(model.outputs.head.name)

    model.nodes.find(_.outputTensor == outputName) match {
      case Some(node: RequantizeNode) => QuantizedFormat(node.output.bits, node.output.signed)
      case Some(node: ConvNode) => QuantizedFormat(node.accumulator.bits, node.accumulator.signed)
      case Some(node: LinearNode) => QuantizedFormat(node.accumulator.bits, node.accumulator.signed)
      case Some(other) => throw new IllegalArgumentException(s"Cannot determine model output representation from ${other.nodeType}")
      case None => throw new IllegalArgumentException(s"No node produces model output '$outputName'")
    }
  }
}