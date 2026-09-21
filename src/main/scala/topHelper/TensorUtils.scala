package topHelper

import chisel3._

object TensorUtils {

  def tensor(shape: Seq[Int], element: Data): Data =
    shape match {
      case Seq() => element.cloneType
      case head +: tail => Vec(head, tensor(tail, element))
    }

  def resolveReshapeShape(inputShape: Seq[Int], targetShape: Seq[Int]): Seq[Int] = {
    require(targetShape.nonEmpty, "Reshape output shape must not be empty")
    require(targetShape.count(_ == -1) <= 1, s"Reshape can contain at most one -1, got $targetShape")

    require(targetShape.forall(_ >= -1), s"Invalid reshape dimensions: $targetShape")

    // Hardware tensors omit the batch dimension
    val onnxInputShape = 1 +: inputShape

    // ONNX allowzero=0:
    // 0 means copy the corresponding input dimension.
    val copiedShape = targetShape.zipWithIndex.map {
      case (0, index) =>
        require(index < onnxInputShape.length, s"Cannot copy dimension $index from input shape $onnxInputShape")
        onnxInputShape(index)
      case (dim, _) =>
        dim
    }

    val inputElements = inputShape.product
    val knownElements = copiedShape.filter(_ != -1).product

    val resolvedShape =
      if (copiedShape.contains(-1)) {
        require(knownElements > 0 && inputElements % knownElements == 0, s"Cannot reshape $inputShape into $targetShape")
        val inferredDimension = inputElements / knownElements

        copiedShape.map {
          case -1 => inferredDimension
          case dim => dim
        }
      } else {
        copiedShape
      }

    require(resolvedShape.product == inputElements, s"Reshape changes element count from $inputElements to ${resolvedShape.product}")

    // Remove the ONNX batch dimension for the hardware representation.
    if (resolvedShape.length > 1 && resolvedShape.head == 1)
      resolvedShape.tail
    else
      resolvedShape
  }
}