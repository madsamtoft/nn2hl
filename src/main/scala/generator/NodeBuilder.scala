package generator

import chisel3._
import interfaces.{TraversalStreamPort, TensorStreamPort}
import model._
import operators._
import config.HardwareConfig._

object NodeBuilder {

  private def connectOperator(input: StreamTensor, opIn: TensorStreamPort, opOut: TensorStreamPort,
                              shape: Seq[Int], bitWidth: Int): StreamTensor = {
    opIn <> input.port
    StreamTensor(opOut, shape, bitWidth, input.lanes)
  }

  private def connectTraversalOperator(input: TraversalTensor, opIn: TraversalStreamPort, opOut: TensorStreamPort,
                                    shape: Seq[Int], bitWidth: Int): StreamTensor = {
    opIn <> input.port
    StreamTensor(opOut, shape, bitWidth, input.lanes)
  }

  def buildTraversalNode(model: QuantizedModel, node: ModelNode, input: TraversalTensor, parallelism: Int): StreamTensor = {
    require(input.lanes == parallelism)
    node match {
      case n: ConvNode => buildConv(model, n, input, parallelism)
      case n: LinearNode => buildLinear(model, n, input, parallelism)
      case n: MaxPoolNode => buildMaxPool(n, input, parallelism)
      case n: SoftmaxNode => buildSoftMax(n, input, parallelism)
      case other => throw new IllegalArgumentException(s"${other.nodeType} requires a stream input")
    }
  }

  def buildStreamNode(node: ModelNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    require(input.lanes == parallelism)
    node match {
      case n: FlattenNode => buildFlatten(n, input, parallelism)
      case n: ReLUNode => buildReLU(n, input, parallelism)
      case n: RequantizeNode => buildRequantize(n, input, parallelism)
      case n: ReshapeNode => buildReshape(n, input, parallelism)
      case n: TanhNode => buildTanh(n, input, parallelism)
      case other => throw new IllegalArgumentException(s"${other.nodeType} requires a stored input tensor")
    }
  }

  private def buildConv(model: QuantizedModel, node: ConvNode, input: TraversalTensor, parallelism: Int): StreamTensor = {
    require(input.bitWidth == node.input.bits, s"Conv '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    require(input.shape.length == 3, s"Conv expects input shape [C, H, W], got ${input.shape.mkString("[", ", ", "]")}")
    val inChannels = input.shape(0)
    val inputHeight = input.shape(1)
    val inputWidth = input.shape(2)

    val weightShape = node.weight.shape
    require(weightShape.length == 4, s"Conv weights must have shape [OC, IC, KH, KW], got ${weightShape.mkString("[", ", ", "]")}")
    val outChannels = weightShape(0)
    val weightInChannels = weightShape(1)
    val kernelHeight = weightShape(2)
    val kernelWidth = weightShape(3)
    require(weightInChannels == inChannels, s"Conv expects $weightInChannels input channels, got $inChannels")
    require(kernelHeight == kernelWidth, "Current Conv implementation requires a square kernel")
    val kernelSize = kernelHeight

    require(node.input.bits == activationBitWidth, s"Current Conv implementation requires $activationBitWidth-bit input, model specifies ${node.input.bits}")
    require(node.weight.bits == weightBitWidth, s"Current Conv implementation requires $weightBitWidth-bit weights, model specifies ${node.weight.bits}")
    require(node.bias.bits == biasBitWidth, s"Current Conv implementation requires $biasBitWidth-bit bias, model specifies ${node.bias.bits}")
    require(node.accumulator.bits == accumulatorBitWidth, s"Current Conv implementation requires $accumulatorBitWidth-bit accumulator, model specifies ${node.accumulator.bits}")

    require(node.attributes.group == 1 && node.attributes.dilations.forall(_ == 1), "Current Conv supports group=1 and dilation=1")
    val strides = node.attributes.strides
    require(strides.length == 2, s"Expected Conv stride [height, width], got $strides")
    require(strides(0) == strides(1), "Current Conv implementation requires equal horizontal and vertical stride")
    val stride = strides.head

    val pads = node.attributes.pads
    require(pads.length == 4, s"Expected Conv padding [top, left, bottom, right], got $pads")
    require(pads.forall(_ == pads.head), "Current Conv implementation requires equal padding on all sides")
    val padding = pads.head

    val outputHeight = (inputHeight + 2 * padding - kernelSize) / stride + 1
    val outputWidth = (inputWidth + 2 * padding - kernelSize) / stride + 1
    val outputShape = Seq(outChannels, outputHeight, outputWidth)
    require(outputShape == node.outputShape, "Conv output shape mismatch")
    val weightData = model.parameter(node.weight.name).file.toString
    val biasData = model.parameter(node.bias.name).file.toString
    val conv = Module(new Conv(inChannels, outChannels, inputHeight, inputWidth, kernelSize, stride, padding,
      parallelism, weightData, biasData))

    connectTraversalOperator(input, conv.io.in, conv.io.out, outputShape, node.accumulator.bits)
  }

  private def buildFlatten(node: FlattenNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    val outputShape = node.outputShape
    require(outputShape.product == input.shape.product, "Flatten changes element count")

    val flatten = Module(new Flatten(parallelism, input.bitWidth))
    connectOperator(input, flatten.io.in, flatten.io.out, outputShape, input.bitWidth)
  }

  private def buildLinear(model: QuantizedModel, node: LinearNode, input: TraversalTensor, parallelism: Int): StreamTensor = {
    require(input.shape.length == 1, s"Linear expects input shape [features], got ${input.shape.mkString("[", ", ", "]")}")
    val inFeatures = input.shape.head

    val weightShape = node.weight.shape
    require(weightShape.length == 2, s"Linear weights must have shape [OF, IF], got ${weightShape.mkString("[", ", ", "]")}")
    val outFeatures = weightShape(0)
    val weightInFeatures = weightShape(1)
    require(weightInFeatures == inFeatures, s"Linear '${node.name}' expects $weightInFeatures input features, got $inFeatures")

    require(input.bitWidth == node.input.bits, s"Linear '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    require(node.input.bits == activationBitWidth, s"Current Linear implementation requires $activationBitWidth-bit input, model specifies ${node.input.bits}")
    require(node.weight.bits == weightBitWidth, s"Current Linear implementation requires $weightBitWidth-bit weights, model specifies ${node.weight.bits}")
    require(node.bias.bits == biasBitWidth, s"Current Linear implementation requires $biasBitWidth-bit bias, model specifies ${node.bias.bits}")
    require(node.accumulator.bits == accumulatorBitWidth, s"Current Linear implementation requires $accumulatorBitWidth-bit accumulator, model specifies ${node.accumulator.bits}")
    require(node.outputShape == Seq(outFeatures), s"Linear '${node.name}' output shape ${node.outputShape} does not match ${Seq(outFeatures)}")

    val weightData = model.parameter(node.weight.name).file.toString
    val biasData = model.parameter(node.bias.name).file.toString
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightData, biasData))

    connectTraversalOperator(input, linear.io.in, linear.io.out, Seq(outFeatures), node.accumulator.bits)
  }

  private def buildMaxPool(node: MaxPoolNode, input: TraversalTensor, parallelism: Int): StreamTensor = {
    require(input.bitWidth == node.input.bits,
      s"MaxPool '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit"
    )

    val maxPool = Module(new MaxPool(
      parallelism,
      input.bitWidth
    ))

    connectTraversalOperator(
      input,
      maxPool.io.in,
      maxPool.io.out,
      node.outputShape,
      input.bitWidth
    )
  }

  private def buildReLU(node: ReLUNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    val relu = Module(new ReLU(parallelism, input.bitWidth))
    connectOperator(input, relu.io.in, relu.io.out, input.shape, input.bitWidth)
  }

  private def buildRequantize(node: RequantizeNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    val requant = Module(new Requantize(parallelism, input.bitWidth, node.output.bits, node.requantization.scale,
      node.output.zeroPoint))
    connectOperator(input, requant.io.in, requant.io.out, input.shape, node.output.bits)
  }

  private def buildReshape(node: ReshapeNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    require(input.shape.product == node.outputShape.product, s"Reshape '${node.name}' element count mismatch")
    val reshape = Module(new Reshape(parallelism, input.bitWidth))
    connectOperator(input, reshape.io.in, reshape.io.out, node.outputShape, input.bitWidth)
  }

  private def buildSoftMax(node: SoftmaxNode, input: TraversalTensor, parallelism: Int): StreamTensor = {
    val softmax = Module(new Softmax(input.shape, node.attributes.axis, parallelism, input.bitWidth,
      node.output.bits, node.input.scale, node.output.scale, node.output.zeroPoint))
    connectTraversalOperator(input, softmax.io.in, softmax.io.out, input.shape, node.output.bits)
  }

  private def buildTanh(node: TanhNode, input: StreamTensor, parallelism: Int): StreamTensor = {
    require(input.bitWidth == node.input.bits, s"Tanh '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    val tanh = Module(new Tanh(parallelism, input.bitWidth, node.output.bits, node.input.scale, node.output.scale,
      node.input.zeroPoint, node.output.zeroPoint))
    connectOperator(input, tanh.io.in, tanh.io.out, input.shape, node.output.bits)
  }
}
