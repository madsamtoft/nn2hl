package model

import chisel3._
import chisel3.util.DecoupledIO

import memory.{TensorMemory, TensorMemoryReadIO, TensorTransfer}
import operators._
import topHelper.DataTypes._

sealed trait HardwareTensor {
  def shape: Seq[Int]
  def bitWidth: Int
  def lanes: Int
}

case class HardwareStreamTensor(data: TensorTransfer, shape: Seq[Int], bitWidth: Int, lanes: Int, valid: Bool, ready: Bool) extends HardwareTensor

case class HardwareMemoryTensor(read: TensorMemoryReadIO, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor

object ModelBuilder {

  private def connectOperator(input: HardwareStreamTensor, opIn: DecoupledIO[TensorTransfer], opOut: DecoupledIO[TensorTransfer],
                              shape: Seq[Int], bitWidth: Int): HardwareStreamTensor = {
    opIn.bits := input.data
    opIn.valid := input.valid
    input.ready := opIn.ready

    val outputReady = Wire(Bool())
    opOut.ready := outputReady

    HardwareStreamTensor(opOut.bits, shape, bitWidth, input.lanes, opOut.valid, outputReady)
  }

  private def connectMemoryOperator(input: HardwareMemoryTensor, opIn: TensorMemoryReadIO, opOut: DecoupledIO[TensorTransfer],
                                    shape: Seq[Int], bitWidth: Int): HardwareStreamTensor = {
    input.read.request := opIn.request
    input.read.address := opIn.address
    input.read.enable := opIn.enable
    opIn.ready := input.read.ready
    opIn.data := input.read.data
    input.read.release := opIn.release

    val outputReady = Wire(Bool())
    opOut.ready := outputReady

    HardwareStreamTensor(opOut.bits, shape, bitWidth, input.lanes, opOut.valid, outputReady)
  }

  private def requireStream(input: HardwareTensor, name: String): HardwareStreamTensor = input match {
    case stream: HardwareStreamTensor => stream
    case _: HardwareMemoryTensor => throw new IllegalArgumentException(s"Node '$name' requires streamed input, but received TensorMemory input")
  }

  private def requireMemory(input: HardwareTensor, name: String): HardwareMemoryTensor = input match {
    case memory: HardwareMemoryTensor => memory
    case _: HardwareStreamTensor => throw new IllegalArgumentException(s"Node '$name' requires TensorMemory input, but received streamed input")
  }

  def buildMemory(name: String, input: HardwareStreamTensor): HardwareMemoryTensor = {
    require(input.shape.nonEmpty && input.shape.forall(_ > 0), s"Memory '$name' requires a positive tensor shape")

    val elements = input.shape.foldLeft(BigInt(1))((count, size) => count * size)

    require(elements <= Int.MaxValue, s"Memory '$name' tensor is too large")

    val memory = Module(new TensorMemory(elements.toInt, input.lanes, input.bitWidth))

    memory.suggestName(name.replaceAll("[^A-Za-z0-9_]", "_"))
    memory.io.write.bits := input.data
    memory.io.write.valid := input.valid
    input.ready := memory.io.write.ready

    HardwareMemoryTensor(memory.io.read, input.shape, input.bitWidth, input.lanes)
  }

  def build(model: QuantizedModel, node: ModelNode, input: HardwareTensor, parallelism: Int): HardwareStreamTensor = {
    require(input.lanes == parallelism, s"Node '${node.name}' received ${input.lanes} lanes, expected $parallelism")
    node match {
      case node: ConvNode => buildConv(model, node, requireMemory(input, node.name), parallelism)
      case node: LinearNode => buildLinear(model, node, requireMemory(input, node.name), parallelism)
      case node: SoftMaxNode => buildSoftMax(node, requireMemory(input, node.name), parallelism)
      case node: FlattenNode => buildFlatten(node, requireStream(input, node.name), parallelism)
      case node: ReLuNode => buildReLu(node, requireStream(input, node.name), parallelism)
      case node: RequantizeNode => buildRequantize(node, requireStream(input, node.name), parallelism)
      case node: ReshapeNode => buildReshape(node, requireStream(input, node.name), parallelism)
      case node: TanhNode => buildTanh(node, requireStream(input, node.name), parallelism)
      case other => throw new IllegalArgumentException(s"Unsupported node type: ${other.nodeType}")
    }
  }

  private def buildConv(model: QuantizedModel, node: ConvNode, input: HardwareMemoryTensor, parallelism: Int): HardwareStreamTensor = {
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

    connectMemoryOperator(input, conv.io.in, conv.io.out, outputShape, node.accumulator.bits)
  }

  private def buildFlatten(node: FlattenNode, input: HardwareStreamTensor, parallelism: Int): HardwareStreamTensor = {
    require(input.shape.length == 3, s"Flatten expects [C, H, W], got ${input.shape.mkString("[", ", ", "]")}")
    val outputShape = Seq(input.shape.product)
    require(node.outputShape == outputShape, s"Flatten '${node.name}' output shape ${node.outputShape} does not match $outputShape")

    val flatten = Module(new Flatten(parallelism, input.bitWidth))
    connectOperator(input, flatten.io.in, flatten.io.out, outputShape, input.bitWidth)
  }

  private def buildLinear(model: QuantizedModel, node: LinearNode, input: HardwareMemoryTensor, parallelism: Int): HardwareStreamTensor = {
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

    connectMemoryOperator(input, linear.io.in, linear.io.out, Seq(outFeatures), node.accumulator.bits)
  }

  private def buildReLu(node: ReLuNode, input: HardwareStreamTensor, parallelism: Int): HardwareStreamTensor = {
    val relu = Module(new ReLu(parallelism, input.bitWidth))
    connectOperator(input, relu.io.in, relu.io.out, input.shape, input.bitWidth)
  }

  private def buildRequantize(node: RequantizeNode, input: HardwareStreamTensor, parallelism: Int): HardwareStreamTensor = {
    val requant = Module(new Requantize(parallelism, input.bitWidth, node.output.bits, node.requantization.scale,
      node.output.zeroPoint))
    connectOperator(input, requant.io.in, requant.io.out, input.shape, node.output.bits)
  }

  private def buildReshape(node: ReshapeNode, input: HardwareStreamTensor, parallelism: Int): HardwareStreamTensor = {
    require(input.shape.product == node.outputShape.product, s"Reshape '${node.name}' element count mismatch")
    val reshape = Module(new Reshape(parallelism, input.bitWidth))
    connectOperator(input, reshape.io.in, reshape.io.out, node.outputShape, input.bitWidth)
  }

  private def buildSoftMax(node: SoftMaxNode, input: HardwareMemoryTensor, parallelism: Int): HardwareStreamTensor = {
    require(input.shape.length == 1, s"SoftMax expects a one-dimensional tensor, got ${input.shape.mkString("[", ", ", "]")}")
    val softmax = Module(new SoftMax(input.shape.head, parallelism, input.bitWidth, node.output.bits,
      node.input.scale, node.output.scale, node.output.zeroPoint))
    connectMemoryOperator(input, softmax.io.in, softmax.io.out, input.shape, node.output.bits)
  }

  private def buildTanh(node: TanhNode, input: HardwareStreamTensor, parallelism: Int): HardwareStreamTensor = {
    require(input.bitWidth == node.input.bits, s"Tanh '${node.name}' expects ${node.input.bits}-bit input, got ${input.bitWidth}-bit")
    val tanh = Module(new Tanh(parallelism, input.bitWidth, node.output.bits, node.input.scale, node.output.scale,
      node.input.zeroPoint, node.output.zeroPoint))
    connectOperator(input, tanh.io.in, tanh.io.out, input.shape, node.output.bits)
  }
}
