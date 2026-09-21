package model

import chisel3._
import operators._
import topHelper.DataTypes._

case class HardwareTensor(data: Data, shape: Seq[Int], bitWidth: Int, valid: Bool, ready: Bool)

object ModelBuilder {

  // ==========================================================================
  // Helper
  // ==========================================================================

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case other => throw new IllegalArgumentException(s"Unsupported tensor element type: ${other.getClass.getSimpleName}")
    }

  private def combinationalOutput(input: HardwareTensor, data: Data, shape: Seq[Int],
                                  bitWidth: Int): HardwareTensor = {
    val outputReady = Wire(Bool())

    // Backpressure propagates backwards
    input.ready := outputReady
    HardwareTensor(data, shape, bitWidth, input.valid, outputReady)
  }

  // ==========================================================================
  // Build node
  // ==========================================================================

  def build(model: QuantizedModel, node: ModelNode, input: HardwareTensor, operatorMacs: Int = 1): HardwareTensor =
    node match {
      case node: ConvNode => buildConv(model, node, input, operatorMacs)
      case node: FlattenNode => buildFlatten(node, input)
      case node: LinearNode => buildLinear(model, node, input, operatorMacs)
      case node: ReLuNode => buildReLu(node, input)
      case node: RequantizeNode => buildRequantize(node, input)
      case node: ReshapeNode => buildReshape(node, input)
      case node: TanhNode => buildTanh(node, input)
      case other => throw new IllegalArgumentException(s"Unsupported node type: ${other.nodeType}")
    }

  // ==========================================================================
  // Conv
  // ==========================================================================

  private def buildConv(model: QuantizedModel, node: ConvNode, input: HardwareTensor, macCount: Int): HardwareTensor = {
    require(input.bitWidth == node.input.bits, s"Conv '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit"
    )
    // Input dimensions
    require(input.shape.length == 3, s"Conv expects input shape [C, H, W], got ${input.shape.mkString("[", ", ", "]")}")
    val inChannels = input.shape(0)
    val inputHeight = input.shape(1)
    val inputWidth = input.shape(2)

    // Weight dimensions
    val weightShape = node.weight.shape
    require(weightShape.length == 4, s"Conv weights must have shape [OC, IC, KH, KW], got ${weightShape.mkString("[", ", ", "]")}")
    val outChannels = weightShape(0)
    val weightInChannels = weightShape(1)
    val kernelHeight = weightShape(2)
    val kernelWidth = weightShape(3)
    require(weightInChannels == inChannels, s"Conv expects $weightInChannels input channels, got $inChannels")
    require(kernelHeight == kernelWidth, "Current Conv implementation requires a square kernel")
    val kernelSize = kernelHeight

    // Bit-width validation
    require(node.input.bits == activationBitWidth, s"Current Conv implementation requires $activationBitWidth-bit input, " + s"model specifies ${node.input.bits}")
    require(node.weight.bits == weightBitWidth, s"Current Conv implementation requires $weightBitWidth-bit weights, " + s"model specifies ${node.weight.bits}")
    require(node.bias.bits == biasBitWidth, s"Current Conv implementation requires $biasBitWidth-bit bias, " + s"model specifies ${node.bias.bits}")
    require(node.accumulator.bits == accumulatorBitWidth, s"Current Conv implementation requires $accumulatorBitWidth-bit accumulator, " + s"model specifies ${node.accumulator.bits}")

    // Stride
    val strides = node.attributes.strides
    require(strides.length == 2, s"Expected Conv stride [height, width], got $strides")
    require(strides(0) == strides(1), "Current Conv implementation requires equal horizontal and vertical stride")
    val stride = strides.head

    // Padding
    val pads = node.attributes.pads
    require(pads.length == 4, s"Expected Conv padding [top, left, bottom, right], got $pads")
    require(pads.forall(_ == pads.head), "Current Conv implementation requires equal padding on all sides")
    val padding = pads.head

    // Mac
    require(macCount > 0, s"Conv '${node.name}' requires at least one MAC")

    // Output dimensions
    val outputHeight = ((inputHeight + 2 * padding - kernelSize) / stride) + 1
    val outputWidth = ((inputWidth + 2 * padding - kernelSize) / stride) + 1

    val outputShape = Seq(outChannels, outputHeight, outputWidth)

    // Create Conv
    val conv = Module(new Conv(inChannels, outChannels, inputHeight, inputWidth,
      kernelSize, stride, padding, macCount))
    conv.io.in.bits := input.data
    conv.io.in.valid := input.valid

    // Conv tells the previous operator when it can accept data
    input.ready := conv.io.in.ready

    // Parameters
    val weightData = model.parameter(node.weight.name)
    val biasData = model.parameter(node.bias.name)

    for {oc <- 0 until outChannels; ic <- 0 until inChannels; kh <- 0 until kernelSize; kw <- 0 until kernelSize} {
      conv.io.weights(oc)(ic)(kh)(kw) := weightData(oc, ic, kh, kw).S(weightBitWidth.W)
    }

    for (oc <- 0 until outChannels) {
      conv.io.bias(oc) := biasData(oc).S(biasBitWidth.W)
    }

    val outputReady = Wire(Bool())
    conv.io.out.ready := outputReady
    HardwareTensor(conv.io.out.bits, outputShape, node.accumulator.bits, conv.io.out.valid, outputReady)
  }

  // ==========================================================================
  // Flatten
  // ==========================================================================

  private def buildFlatten(node: FlattenNode, input: HardwareTensor): HardwareTensor = {
    require(input.shape.length == 3, s"Flatten expects [C,H,W], got ${input.shape.mkString("[", ", ", "]")}")
    val channels = input.shape(0)
    val height = input.shape(1)
    val width = input.shape(2)

    val flatten = Module(new Flatten(channels, height, width))
    flatten.io.in := input.data

    combinationalOutput(input, flatten.io.out, Seq(channels * height * width), input.bitWidth)
  }

  // ==========================================================================
  // Linear
  // ==========================================================================

  private def buildLinear(model: QuantizedModel, node: LinearNode, input: HardwareTensor, macCount: Int): HardwareTensor = {
    // Input dimensions
    require(input.shape.length == 1, s"Linear expects input shape [features], got ${input.shape.mkString("[", ", ", "]")}")
    val inFeatures = input.shape.head

    // Weight dimensions
    val weightShape = node.weight.shape
    require(weightShape.length == 2, s"Linear weights must have shape [OF, IF], got ${weightShape.mkString("[", ", ", "]")}")

    val outFeatures = weightShape(0)
    val weightInFeatures = weightShape(1)
    require(weightInFeatures == inFeatures, s"Linear '${node.name}' expects $weightInFeatures input features, got $inFeatures")

    // Bit-width validation
    require(input.bitWidth == node.input.bits, s"Linear '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    require(node.input.bits == activationBitWidth, s"Current Linear implementation requires $activationBitWidth-bit input, model specifies ${node.input.bits}")
    require(node.weight.bits == weightBitWidth, s"Current Linear implementation requires $weightBitWidth-bit weights, model specifies ${node.weight.bits}")
    require(node.bias.bits == biasBitWidth, s"Current Linear implementation requires $biasBitWidth-bit bias, model specifies ${node.bias.bits}")
    require(node.accumulator.bits == accumulatorBitWidth, s"Current Linear implementation requires $accumulatorBitWidth-bit accumulator, model specifies ${node.accumulator.bits}")

    // Create Linear
    val linear = Module(new Linear(inFeatures, outFeatures, macCount))
    linear.io.in.bits := input.data
    linear.io.in.valid := input.valid

    input.ready := linear.io.in.ready

    // Parameters
    val weightData = model.parameter(node.weight.name)
    val biasData = model.parameter(node.bias.name)

    for {out <- 0 until outFeatures; in <- 0 until inFeatures} {
      linear.io.weights(out)(in) := weightData(out, in).S(weightBitWidth.W)
    }

    for (out <- 0 until outFeatures) {
      linear.io.bias(out) := biasData(out).S(biasBitWidth.W)
    }

    // Linear output
    val outputReady = Wire(Bool())
    linear.io.out.ready := outputReady

    HardwareTensor(linear.io.out.bits, Seq(outFeatures), node.accumulator.bits, linear.io.out.valid, outputReady)
  }

  // ==========================================================================
  // ReLu
  // ==========================================================================

  private def buildReLu(node: ReLuNode, input: HardwareTensor): HardwareTensor = {
    val relu = Module(new ReLu(input.shape))
    relu.io.in := input.data
    combinationalOutput(input, relu.io.out, input.shape, input.bitWidth)
  }

  // ==========================================================================
  // Requantize
  // ==========================================================================

  private def buildRequantize(node: RequantizeNode, input: HardwareTensor): HardwareTensor = {
    val requant = Module(new Requantize(input.shape, input.bitWidth, node.output.bits, node.requantization.scale, node.output.zeroPoint))
    requant.io.in := input.data
    combinationalOutput(input, requant.io.out, input.shape, node.output.bits)
  }

  // ==========================================================================
  // Reshape
  // ==========================================================================

  private def buildReshape(node: ReshapeNode, input: HardwareTensor): HardwareTensor = {
    require(node.shape.nonEmpty, s"Reshape '${node.name}' output shape must not be empty")
    require(node.shape.forall(_ > 0), s"Reshape '${node.name}' dimensions must be positive, got ${node.shape}")

    val inputElements = input.shape.product
    val outputElements = node.shape.product
    require(inputElements == outputElements, s"Reshape '${node.name}' cannot reshape ${input.shape} ($inputElements elements) into ${node.shape} ($outputElements elements)")

    val reshaped = Wire(topHelper.TensorUtils.tensor(node.shape, SInt(input.bitWidth.W)))

    val inputData = getElements(input.data)
    val outputData = getElements(reshaped)
    require(inputData.length == outputData.length, s"Reshape '${node.name}' element count mismatch")

    outputData.zip(inputData).foreach { case (out, in) => out := in }

    combinationalOutput(input, reshaped, node.shape, input.bitWidth)
  }

  // ==========================================================================
  // Tanh
  // ==========================================================================

  private def buildTanh(node: TanhNode, input: HardwareTensor): HardwareTensor = {
    val tanh = Module(new Tanh(input.shape, node.input.scale, node.output.scale, node.input.zeroPoint, node.output.zeroPoint))
    tanh.io.in := input.data
    combinationalOutput( input, tanh.io.out, input.shape, node.output.bits)
  }
}