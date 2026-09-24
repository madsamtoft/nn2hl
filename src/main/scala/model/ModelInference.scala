package model

object ModelInference {
  def convOutputShape(inputShape: Seq[Int], weightShape: Seq[Int], attributes: ConvAttributes): Seq[Int] = {
    require(inputShape.length == 3, s"Conv expects input [C,H,W], got ${ inputShape.mkString("[", ", ", "]") }")
    require(weightShape.length == 4, s"Conv expects weights [OC,IC,KH,KW], got ${ weightShape.mkString("[", ", ", "]") }")

    val inputHeight = inputShape(1)
    val inputWidth = inputShape(2)
    val outputChannels = weightShape(0)
    val kernelHeight = weightShape(2)
    val kernelWidth = weightShape(3)
    val dilationHeight = attributes.dilations(0)
    val dilationWidth = attributes.dilations(1)
    val strideHeight = attributes.strides(0)
    val strideWidth = attributes.strides(1)
    val padTop = attributes.pads(0)
    val padLeft = attributes.pads(1)
    val padBottom = attributes.pads(2)
    val padRight = attributes.pads(3)

    val effectiveKernelHeight = dilationHeight * (kernelHeight - 1) + 1
    val effectiveKernelWidth = dilationWidth * (kernelWidth - 1) + 1

    val outputHeight = (inputHeight + padTop + padBottom - effectiveKernelHeight) / strideHeight + 1
    val outputWidth = (inputWidth + padLeft + padRight - effectiveKernelWidth) / strideWidth + 1

    Seq(outputChannels, outputHeight, outputWidth)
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
