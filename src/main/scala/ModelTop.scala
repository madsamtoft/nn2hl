import chisel3._

import model._
import operators._
import topHelper.DataTypes._

class ModelTop(modelName: String) extends Module {

  // ==========================================================================
  // Load model
  // ==========================================================================

  private val model = ModelLoader.load(modelName)

  require(model.inputs.length == 1, "Currently only models with one input are supported")
  require(model.outputs.length == 1, "Currently only models with one output are supported")

  // ==========================================================================
  // Validate current supported graph
  // ==========================================================================

  require(model.nodes.length == 3, s"Current trial expects 3 nodes, found ${model.nodes.length}")

  private val convNode =
    model.nodes(0) match {
      case node: ConvNode => node
      case other =>
        throw new IllegalArgumentException(
          s"Expected Conv as node 0, found ${other.nodeType}"
        )
    }

  private val flattenNode =
    model.nodes(1) match {
      case node: FlattenNode => node
      case other =>
        throw new IllegalArgumentException(
          s"Expected Flatten as node 1, found ${other.nodeType}"
        )
    }

  private val linearNode =
    model.nodes(2) match {
      case node: LinearNode => node
      case other =>
        throw new IllegalArgumentException(
          s"Expected Linear as node 2, found ${other.nodeType}"
        )
    }

  // ==========================================================================
  // Input dimensions
  // ==========================================================================

  private val inputShape = model.inputs.head.shape

  require(inputShape.length == 4, s"Expected NCHW input, got ${inputShape.mkString("[", ", ", "]")}")

  private val batch = inputShape(0)
  private val inChannels = inputShape(1)
  private val inputHeight = inputShape(2)
  private val inputWidth = inputShape(3)

  require(batch == 1, "Current hardware generator only supports batch size 1")

  // ==========================================================================
  // Conv dimensions
  // ==========================================================================

  private val convWeightShape = convNode.weight.shape

  require(convWeightShape.length == 4, "Conv weights must have shape [OC, IC, KH, KW]")

  private val outChannels = convWeightShape(0)
  private val weightInChannels = convWeightShape(1)
  private val kernelHeight = convWeightShape(2)
  private val kernelWidth = convWeightShape(3)

  require(weightInChannels == inChannels, s"Conv expects $weightInChannels input channels, model input has $inChannels")
  require(kernelHeight == kernelWidth, "Current Conv implementation requires a square kernel")

  private val kernelSize = kernelHeight
  private val strideHeight = convNode.attributes.strides(0)
  private val strideWidth = convNode.attributes.strides(1)

  require(strideHeight == strideWidth, "Current Conv implementation requires equal horizontal and vertical stride")

  private val stride = strideHeight
  private val pads = convNode.attributes.pads

  require(pads.length == 4, "Expected Conv padding [top, left, bottom, right]")
  require(pads(0) == pads(1) && pads(1) == pads(2) && pads(2) == pads(3),
          "Current Conv implementation requires equal padding on all sides")

  private val padding = pads.head
  private val convHeight = ((inputHeight + 2 * padding - kernelSize) / stride) + 1
  private val convWidth = ((inputWidth + 2 * padding - kernelSize) / stride) + 1
  private val convElements = outChannels * convHeight * convWidth

  // ==========================================================================
  // Linear dimensions
  // ==========================================================================

  private val linearWeightShape = linearNode.weight.shape

  require(linearWeightShape.length == 2, "Linear weights must have shape [OF, IF]")

  private val outFeatures =linearWeightShape(0)
  private val inFeatures = linearWeightShape(1)

  require(inFeatures == convElements, s"Flatten produces $convElements elements but Linear expects $inFeatures")

  // ==========================================================================
  // Top-level IO
  // ==========================================================================

  val io = IO(new Bundle {
    val in = Input(Vec(inChannels, Vec(inputHeight, Vec(inputWidth, SInt(activationBitWidth.W)))))
    val out = Output(Vec(outFeatures, SInt(activationBitWidth.W)))
  })

  // ==========================================================================
  // Parameters
  // ==========================================================================

  private val convWeightData = model.parameter(convNode.weight.name)
  private val convBiasData = model.parameter(convNode.bias.name)
  private val linearWeightData = model.parameter(linearNode.weight.name)
  private val linearBiasData = model.parameter(linearNode.bias.name)

  // ==========================================================================
  // Conv
  // ==========================================================================

  private val conv = Module(new Conv(inChannels, outChannels, inputHeight, inputWidth, kernelSize, stride, padding))
  conv.io.in := io.in

  for { oc <- 0 until outChannels; ic <- 0 until inChannels; kh <- 0 until kernelSize; kw <- 0 until kernelSize } {
    conv.io.weights(oc)(ic)(kh)(kw) := convWeightData(oc, ic, kh, kw).S(weightBitWidth.W)
  }

  for (oc <- 0 until outChannels) {
    conv.io.bias(oc) := convBiasData(oc).S(biasBitWidth.W)
  }

  // ==========================================================================
  // ReLU
  // ==========================================================================

  private val relu = Module(new ReLu(Seq(outChannels, convHeight, convWidth)))
  for { oc <- 0 until outChannels; h  <- 0 until convHeight; w  <- 0 until convWidth } {
    val index = oc * convHeight * convWidth + h * convWidth + w
    relu.io.in(index) := conv.io.out(oc)(h)(w)
  }

  // ==========================================================================
  // Conv requantization
  // ==========================================================================

  private val convRequant = Module(
    new Requantize(
      shape = Seq(outChannels, convHeight, convWidth),
      inputWidth = accumulatorBitWidth,
      outputWidth = activationBitWidth,
      scale = convNode.requantization.scale,
      outputZeroPoint = convNode.output.zeroPoint
    )
  )
  convRequant.io.in := relu.io.out

  // ==========================================================================
  // Flatten
  // ==========================================================================

  private val flatten = Module(new Flatten(outChannels, convHeight, convWidth))

  for { oc <- 0 until outChannels; h <- 0 until convHeight; w <- 0 until convWidth } {
    val index = oc * convHeight * convWidth + h * convWidth + w
    flatten.io.in(oc)(h)(w) := convRequant.io.out(index)
  }

  // ==========================================================================
  // Linear
  // ==========================================================================

  private val linear = Module(new Linear(inFeatures, outFeatures))
  linear.io.in := flatten.io.out

  for { out <- 0 until outFeatures; in <- 0 until inFeatures } {
    linear.io.weights(out)(in) := linearWeightData(out, in).S(weightBitWidth.W)
  }

  for (out <- 0 until outFeatures) {
    linear.io.bias(out) := linearBiasData(out).S(biasBitWidth.W)
  }

  // ==========================================================================
  // Linear requantization
  // ==========================================================================

  private val linearRequant = Module(
    new Requantize(
      shape = Seq(outFeatures),
      inputWidth = accumulatorBitWidth,
      outputWidth = activationBitWidth,
      scale = linearNode.requantization.scale,
      outputZeroPoint = linearNode.output.zeroPoint
    )
  )

  linearRequant.io.in := linear.io.out

  io.out := linearRequant.io.out
}