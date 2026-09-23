package topHelper

import chisel3._

object TensorUtils {

  def tensor(shape: Seq[Int], element: Data): Data =
    shape match {
      case Seq() => element.cloneType
      case head +: tail => Vec(head, tensor(tail, element))
    }

  def resolveReshapeShape(inputShape: Seq[Int], targetShape: Seq[Int], allowZero: Int = 0): Seq[Int] = {
    require(inputShape.forall(_ > 0), s"Reshape input dimensions must be positive, got $inputShape")
    require(allowZero == 0 || allowZero == 1, s"Reshape allowzero must be 0 or 1, got $allowZero")
    require(targetShape.count(_ == -1) <= 1, s"Reshape can contain at most one -1, got $targetShape")
    require(targetShape.forall(_ >= -1), s"Invalid reshape dimensions: $targetShape")

    // Hardware representation omits batch=1.
    val onnxInputShape = 1 +: inputShape

    val copiedShape = targetShape.zipWithIndex.map {
      case (0, index) if allowZero == 0 =>
        require(index < onnxInputShape.length, s"Cannot copy dimension $index from input shape $onnxInputShape")
        onnxInputShape(index)
      case (dim, _) =>
        dim
    }

    // Zero-sized tensors are currently unsupported by the generator.
    require(!copiedShape.contains(0), s"Zero-sized reshape dimensions are not supported: $targetShape")

    val inputElements = inputShape.product
    val knownElements = copiedShape.filter(_ != -1).product

    val resolvedShape =
      if (copiedShape.contains(-1)) {
        require(knownElements > 0 && inputElements % knownElements == 0, s"Cannot reshape $inputShape into $targetShape")
        val inferredDimension = inputElements / knownElements
        copiedShape.map { dim =>if (dim == -1) inferredDimension else dim }
      } else {
        copiedShape
      }

    require(resolvedShape.product == inputElements, s"Reshape changes element count from $inputElements to ${resolvedShape.product}")

    // Remove batch=1 from hardware representation.
    if (resolvedShape.headOption.contains(1))
      resolvedShape.tail
    else
      resolvedShape
  }
}