package model

import chisel3._
import chisel3.util.DecoupledIO
import memory.TensorBuffer
import operators._
import memory.helper.StreamTypes.TensorBeat
import operators.SoftMax
import topHelper.DataTypes._

case class HardwareTensor(data: TensorBeat, shape: Seq[Int], bitWidth: Int, lanes: Int, valid: Bool, ready: Bool)

object ModelBuilder {

  private def connectOperator(input: HardwareTensor, operatorIn: DecoupledIO[TensorBeat], operatorOut: DecoupledIO[TensorBeat],
                              shape: Seq[Int], bitWidth: Int): HardwareTensor = {
    operatorIn.bits := input.data
    operatorIn.valid := input.valid
    input.ready := operatorIn.ready

    val outputReady = Wire(Bool())
    operatorOut.ready := outputReady
    HardwareTensor(operatorOut.bits, shape, bitWidth, input.lanes, operatorOut.valid, outputReady)
  }

  /** Add hardware buffering without changing the model's node list or tensor metadata. */
  def buildMemory(name: String, input: HardwareTensor, bufferedTensors: Int = 1): HardwareTensor = {
    require(input.shape.nonEmpty && input.shape.forall(_ > 0), s"Memory '$name' requires a positive tensor shape")
    val elements = input.shape.foldLeft(BigInt(1))((count, size) => count * size)
    require(elements <= Int.MaxValue, s"Memory '$name' tensor is too large")
    val buffer = Module(new TensorBuffer(elements.toInt, input.lanes, input.bitWidth, bufferedTensors))
    buffer.suggestName(name.replaceAll("[^A-Za-z0-9_]", "_"))
    connectOperator(input, buffer.io.in, buffer.io.out, input.shape, input.bitWidth)
  }

  def build(model: QuantizedModel, node: ModelNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    require(input.lanes == parallelism, s"Node '${node.name}' received ${input.lanes} lanes, expected $parallelism")
    node match {
      case node: ConvNode => buildConv(model, node, input, parallelism)
      case node: FlattenNode => buildFlatten(node, input, parallelism)
      case node: LinearNode => buildLinear(model, node, input, parallelism)
      case node: ReLuNode => buildReLu(node, input, parallelism)
      case node: RequantizeNode => buildRequantize(node, input, parallelism)
      case node: ReshapeNode => buildReshape(node, input, parallelism)
      case node: SoftMaxNode => buildSoftMax(node, input, parallelism)
      case node: TanhNode => buildTanh(node, input, parallelism)
      case other => throw new IllegalArgumentException(s"Unsupported node type: ${other.nodeType}")
    }
  }

  private def buildConv(model: QuantizedModel, node: ConvNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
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
    require(node.outputShape == outputShape, s"Conv '${node.name}' output shape ${node.outputShape} does not match $outputShape")

    val weightData = model.parameter(node.weight.name).file.toString
    val biasData = model.parameter(node.bias.name).file.toString
    val conv = Module(new Conv(inChannels, outChannels, inputHeight, inputWidth, kernelSize, stride, padding,
      parallelism, weightData, biasData))

    connectOperator(input, conv.io.in, conv.io.out, outputShape, node.accumulator.bits)
  }

  private def buildFlatten(node: FlattenNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    require(input.shape.length == 3, s"Flatten expects [C, H, W], got ${input.shape.mkString("[", ", ", "]")}")
    val outputShape = Seq(input.shape.product)
    require(node.outputShape == outputShape, s"Flatten '${node.name}' output shape ${node.outputShape} does not match $outputShape")

    val flatten = Module(new Flatten(parallelism, input.bitWidth))
    connectOperator(input, flatten.io.in, flatten.io.out, outputShape, input.bitWidth)
  }

  private def buildLinear(model: QuantizedModel, node: LinearNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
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

    connectOperator(input, linear.io.in, linear.io.out, Seq(outFeatures), node.accumulator.bits)
  }

  private def buildReLu(node: ReLuNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    val relu = Module(new ReLu(parallelism, input.bitWidth))
    connectOperator(input, relu.io.in, relu.io.out, input.shape, input.bitWidth)
  }

  private def buildRequantize(node: RequantizeNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    val requant = Module(new Requantize(parallelism, input.bitWidth, node.output.bits, node.requantization.scale,
      node.output.zeroPoint))
    connectOperator(input, requant.io.in, requant.io.out, input.shape, node.output.bits)
  }

  private def buildReshape(node: ReshapeNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    require(input.shape.product == node.outputShape.product, s"Reshape '${node.name}' element count mismatch")
    val reshape = Module(new Reshape(parallelism, input.bitWidth))
    connectOperator(input, reshape.io.in, reshape.io.out, node.outputShape, input.bitWidth)
  }

  private def buildSoftMax(node: SoftMaxNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    val softmax = Module(new SoftMax(input.shape.head, parallelism, input.bitWidth, node.output.bits,
      node.input.scale, node.output.scale, node.output.zeroPoint))

    connectOperator(input, softmax.io.in, softmax.io.out, input.shape, node.output.bits)
  }

  private def buildTanh(node: TanhNode, input: HardwareTensor, parallelism: Int): HardwareTensor = {
    require(input.bitWidth == node.input.bits, s"Tanh '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    val tanh = Module(new Tanh(parallelism, input.bitWidth, node.output.bits, node.input.scale, node.output.scale,
      node.input.zeroPoint, node.output.zeroPoint))
    connectOperator(input, tanh.io.in, tanh.io.out, input.shape, node.output.bits)
  }
}
