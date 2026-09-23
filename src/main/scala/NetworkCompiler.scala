package model

/**
  * Software-side execution plan for the memory-backed accelerator.
  *
  * This file contains no Chisel hardware.
  * It translates a QuantizedModel into configuration/data that
  * Top / TopConvMAC can use later during hardware elaboration.
  */
object NetworkCompiler {

  /**
    * One convolution operation executed by TopConvMAC.
    *
    * sourceBank/destinationBank describe the ping-pong activation
    * memory schedule.
    *
    * weightBase is the first address of this layer's weights in the
    * combined weight memory.
    */
  case class ConvExecution(
    layerIndex: Int,
    info: ConvLayerInfo,
    weights: Vector[BigInt],
    bias: Int,
    weightBase: Int,
    sourceBank: Int,
    destinationBank: Int
  )

  /**
    * Complete execution plan produced from an exported model.
    */
  case class NetworkPlan(
    modelName: String,
    convolutions: Vector[ConvExecution],
    activationMemorySize: Int,
    weights: Vector[BigInt]
  ) {

    /**
      * Configuration table consumed by Top / TopConvMAC.
      */
    def layers: Seq[ConvLayerInfo] =
      convolutions.map(_.info)
  }

  /**
    * Convenience entry point:
    *
    * model.json -> ModelLoader -> NetworkCompiler
    */
  def compile(modelName: String): NetworkPlan =
    compile(ModelLoader.load(modelName))

  /**
    * Compile an already-loaded model.
    */
  def compile(model: QuantizedModel): NetworkPlan = {

    require(
      model.inputs.size == 1,
      "NetworkCompiler currently supports one model input"
    )

    require(
      model.outputs.size == 1,
      "NetworkCompiler currently supports one model output"
    )

    val operations = Vector.newBuilder[ConvExecution]

    var nodeIndex = 0
    var convIndex = 0
    var weightBase = 0

    while (nodeIndex < model.nodes.length) {

      model.nodes(nodeIndex) match {

        case conv: ConvNode =>

          // ----------------------------------------------------------
          // Determine the input tensor shape.
          //
          // ConvNode.outputShape is [C,H,W], but ConvNode does not
          // directly store its input shape. For the first convolution
          // use the model input. For subsequent convolutions use the
          // previous convolution output.
          // ----------------------------------------------------------

          val inputShape =
            if (convIndex == 0) {
              val shape = model.inputs.head.shape

              require(
                shape.length == 4 && shape.head == 1,
                s"${conv.name}: expected model input [1,C,H,W], " +
                  s"got ${shape.mkString("[", ",", "]")}"
              )

              shape.tail
            } else {
              val previous = operations.result().last.info

              Seq(
                previous.outChannels,
                previous.outputHeight,
                previous.outputWidth
              )
            }

          require(
            inputShape.length == 3,
            s"${conv.name}: expected CHW input shape"
          )

          val inChannels = inputShape(0)
          val inputHeight = inputShape(1)
          val inputWidth = inputShape(2)

          // ----------------------------------------------------------
          // Check the convolution features supported by TopConvMAC.
          // ----------------------------------------------------------

          require(
            conv.attributes.kernelShape.length == 2,
            s"${conv.name}: expected 2D kernel"
          )

          val kernelHeight = conv.attributes.kernelShape(0)
          val kernelWidth = conv.attributes.kernelShape(1)

          require(
            kernelHeight == kernelWidth,
            s"${conv.name}: TopConvMAC currently requires square kernels"
          )

          require(
            conv.attributes.strides.length == 2 &&
              conv.attributes.strides(0) == conv.attributes.strides(1),
            s"${conv.name}: TopConvMAC currently requires equal X/Y stride"
          )

          require(
            conv.attributes.dilations == Seq(1, 1),
            s"${conv.name}: dilation is not currently supported"
          )

          require(
            conv.attributes.group == 1,
            s"${conv.name}: grouped convolution is not currently supported"
          )

          require(
            conv.attributes.pads.length == 4 &&
              conv.attributes.pads.distinct.length == 1,
            s"${conv.name}: TopConvMAC currently requires equal padding"
          )

          // ----------------------------------------------------------
          // Load actual exported integer parameters.
          // ----------------------------------------------------------

          val weightParameter =
            model.parameter(conv.weight.name)

          val biasParameter =
            model.parameter(conv.bias.name)

          require(
            weightParameter.bits == 8 &&
              weightParameter.signed,
            s"${conv.name}: TopConvMAC requires signed INT8 weights"
          )

          require(
            weightParameter.zeroPoint == 0,
            s"${conv.name}: non-zero weight zero points are unsupported"
          )

          require(
            biasParameter.bits == 32 &&
              biasParameter.signed,
            s"${conv.name}: TopConvMAC requires signed INT32 bias"
          )

          /*
           * IMPORTANT:
           *
           * TopConvMAC currently has ONE shared bias input.
           * Therefore the first hardware milestone only supports
           * one output channel.
           */
          require(
            biasParameter.values.length == 1,
            s"${conv.name}: current TopConvMAC supports exactly one bias"
          )

          val biasBigInt =
            biasParameter.values.head

          require(
            biasBigInt.isValidInt,
            s"${conv.name}: bias does not fit Scala Int"
          )

          // ----------------------------------------------------------
          // Look for optional ReLU / Requantize nodes immediately
          // following this convolution.
          // ----------------------------------------------------------

          var nextNode = nodeIndex + 1
          var relu = false
          var requantizationScale = 1.0

          if (
            nextNode < model.nodes.length &&
            model.nodes(nextNode).isInstanceOf[ReLuNode]
          ) {
            relu = true
            nextNode += 1
          }

          if (
            nextNode < model.nodes.length &&
            model.nodes(nextNode).isInstanceOf[RequantizeNode]
          ) {
            val requant =
              model.nodes(nextNode).asInstanceOf[RequantizeNode]

            require(
              requant.output.bits == 8 &&
                requant.output.signed,
              s"${conv.name}: TopConvMAC output must be signed INT8"
            )

            require(
              requant.output.zeroPoint == 0,
              s"${conv.name}: non-zero output zero points are unsupported"
            )

            requantizationScale =
              requant.requantization.scale

            nextNode += 1
          }

          // ----------------------------------------------------------
          // Convert the model representation into the exact
          // configuration representation expected by TopConvMAC.
          // ----------------------------------------------------------

          val layerInfo =
            ConvLayerInfo(
              name = conv.name,
              inChannels = inChannels,
              outChannels = conv.outputShape(0),
              pixelX = inputWidth,
              pixelY = inputHeight,
              kernelSize = kernelHeight,
              stride = conv.attributes.strides(0),
              padding = conv.attributes.pads(0),
              bias = biasBigInt.toInt,
              requantizationScale = requantizationScale,
              relu = relu
            )

          // Ping-pong activation memory.
          val sourceBank =
            convIndex % 2

          val destinationBank =
            1 - sourceBank

          val execution =
            ConvExecution(
              layerIndex = convIndex,
              info = layerInfo,
              weights = weightParameter.values,
              bias = biasBigInt.toInt,
              weightBase = weightBase,
              sourceBank = sourceBank,
              destinationBank = destinationBank
            )

          operations += execution

          weightBase += weightParameter.values.length
          convIndex += 1

          /*
           * Skip ReLU/Requantize nodes that were folded into the
           * TopConvMAC operation.
           */
          nodeIndex = nextNode

        // ------------------------------------------------------------
        // These operators are deliberately rejected for now.
        // ------------------------------------------------------------

        case node =>
          throw new IllegalArgumentException(
            s"NetworkCompiler does not yet support " +
              s"'${node.nodeType}' node '${node.name}'"
          )
      }
    }

    val compiledOperations =
      operations.result()

    require(
      compiledOperations.nonEmpty,
      "NetworkCompiler found no supported convolution operations"
    )

    // Validate that the generated layer program itself is legal.
    ConvLayerInfo.validateProgram(
      compiledOperations.map(_.info)
    )

    val activationMemorySize =
      compiledOperations
        .flatMap { operation =>
          Seq(
            operation.info.inputElements,
            operation.info.outputElements
          )
        }
        .max

    val allWeights =
      compiledOperations.flatMap(_.weights)

    NetworkPlan(
      modelName = model.name,
      convolutions = compiledOperations,
      activationMemorySize = activationMemorySize,
      weights = allWeights
    )
  }
}