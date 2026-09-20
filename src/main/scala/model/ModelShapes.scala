package model

object ModelShapes {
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
}
