package testHelper

import chisel3._
import model._

object TestUtils {
  def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt =>
        Seq(value)

      case vec: Vec[_] =>
        vec.getElements.flatMap(getElements)

      case other =>
        throw new IllegalArgumentException(
          s"Unsupported tensor type: ${other.getClass.getSimpleName}"
        )
    }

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
}
