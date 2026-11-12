package model

import org.json4s._
import org.json4s.native.JsonMethods._

import java.nio.file.{Files, Path, Paths}
import scala.io.Source

import model.ModelInference._

object ModelLoader {

  implicit private val formats: Formats = DefaultFormats

  private def orderNodes(nodes: Seq[ModelNode], modelInputs: Set[String]): Seq[ModelNode] = {
    def visit(remaining: Seq[ModelNode], available: Set[String], ordered: Vector[ModelNode]): Vector[ModelNode] = {
      if (remaining.isEmpty) {
        ordered
      } else {
        // Retain each producer's lowering before another ready branch head.
        val ready = remaining.filter(node => node.inputTensors.forall(available.contains)).take(1)
        require(ready.nonEmpty, s"Could not resolve model graph. Remaining nodes: ${
          remaining.map(node => s"${node.name} <- ${node.inputTensor}").mkString(", ")
        }")
        val produced = ready.map(_.outputTensor).toSet
        visit(remaining.filterNot(ready.contains), available ++ produced, ordered ++ ready)
      }
    }

    visit(remaining = nodes, available = modelInputs, ordered = Vector.empty)
  }

  def load(modelName: String): QuantizedModel = {
    val modelPath = Paths.get("artifacts", modelName, "model.json").normalize()
    loadFrom(modelPath)
  }

  def loadFrom(modelPath: Path): QuantizedModel = {
    require(Files.exists(modelPath), s"Model JSON not found: $modelPath")
    val source = Source.fromFile(modelPath.toFile, "UTF-8")
    val json = try {
      parse(source.mkString)
    } finally {
      source.close()
    }

    val modelDirectory = modelPath.getParent

    val name = string(json, "name")
    val sourceFile = string(json, "source")
    val parameterFormatJson = json \ "parameter_format"

    val parameterFormat = ParameterFormat(string(parameterFormatJson, "encoding"), int(parameterFormatJson, "values_per_line"))
    val inputs = array(json, "inputs").map(parseModelPort)
    val outputs = array(json, "outputs").map(parseModelPort)
    val expandedNodes = parseNodes(array(json, "nodes"), inputs)
    val nodes = orderNodes(expandedNodes, modelInputs = inputs.map(_.name).toSet)
    val quantization = parseQuantization(json \ "quantization")
    val parameters = parseParameters(json \ "parameters", modelDirectory)

    new QuantizedModel(name, sourceFile, parameterFormat, inputs, outputs, nodes, quantization, parameters)
  }

  // ==========================================================================
  // Graph
  // ==========================================================================

  private def parseNodes(jsonNodes: Seq[JValue], inputs: Seq[ModelPort]): Seq[ModelNode] = {
    val tensorShapes = scala.collection.mutable.Map.empty[String, Seq[Int]]
    inputs.foreach { input =>
      require(input.shape.nonEmpty && input.shape.head == 1, s"Expected batch size 1 for input '${input.name}', " + s"got ${input.shape.mkString("[", ", ", "]")}")
      tensorShapes(input.name) = input.shape.tail
    }

    val parsedNodes = scala.collection.mutable.ArrayBuffer.empty[ModelNode]
    var remaining = jsonNodes.toVector

    while (remaining.nonEmpty) {
      val ready = remaining.filter { json =>
        if (string(json, "type") == "Add") {
          val operands = array(json, "inputs")
          require(operands.size == 2, "Add requires exactly two operands")
          operands.forall(v => tensorShapes.contains(string(v, "tensor")))
        }
        else tensorShapes.contains(nodeTensor(json, "input"))
      }
      require(ready.nonEmpty, s"Could not resolve node shapes. Remaining nodes: ${remaining.map(json => string(json, "name")).mkString(", ")}")

      ready.foreach { json =>
        val inputTensor = if (string(json, "type") == "Add") string(array(json, "inputs").head, "tensor")
          else nodeTensor(json, "input")
        val inputShape = tensorShapes(inputTensor)
        val nodes = if (string(json, "type") == "Add") {
          val operands = array(json, "inputs").map(parseQuantizedTensor)
          require(operands.size == 2, "Add requires exactly two operands")
          require(tensorShapes(operands(1).tensor) == inputShape, s"${string(json, "name")}: Add operands must have equal shapes")
          Seq(AddNode(string(json, "name"), operands.head, operands(1), parseQuantizedTensor(json \ "output"),
            inputShape, optionalString(json, "activation")))
        } else parseNode(json, inputShape)
        var currentShape = inputShape

        nodes.foreach { node =>
          currentShape = node match {
            case node: ConvNode => node.outputShape
            case node: FlattenNode => node.outputShape
            case node: LinearNode => node.outputShape
            case node: MaxPoolNode => node.outputShape
            case node: ReshapeNode => node.outputShape
            case node: SoftmaxNode => node.outputShape
            case node: TanhNode => node.outputShape
            case node: AddNode => node.outputShape
            case _: ReLUNode => currentShape
            case _: RequantizeNode => currentShape
            case other => throw new IllegalArgumentException(s"Unsupported node type '${other.nodeType}'")
          }
          tensorShapes(node.outputTensor) = currentShape
        }
        parsedNodes ++= nodes
      }
      remaining = remaining.filterNot(ready.contains)
    }

    parsedNodes.toSeq
  }

  private def parseNode(json: JValue, inputShape: Seq[Int]): Seq[ModelNode] =
    string(json, "type") match {
      case "Conv" => parseConvNodes(json, inputShape)
      case "Flatten" => Seq(parseFlattenNode(json, inputShape))
      case "Linear" => parseLinearNodes(json, inputShape)
      case "MaxPool" => Seq(parseMaxPoolNode(json, inputShape))
      case "Reshape" => Seq(parseReshapeNode(json, inputShape))
      case "Requantize" =>
        val input = parseQuantizedTensor(json \ "input")
        val output = parseQuantizedTensor(json \ "output")
        require(input.signed && output.signed && input.bits == 8 && output.bits == 8,
          "Explicit quantization transitions require signed INT8")
        Seq(RequantizeNode(string(json, "name"), input.tensor, output,
          RequantizationParams(double(json \ "requantization", "scale")), input.zeroPoint))
      case "Softmax" => Seq(parseSoftmaxNode(json, inputShape))
      case "Tanh" => Seq(parseTanhNode(json, inputShape))
      case other => throw new IllegalArgumentException(s"Unsupported model node type: '$other'")
    }

  private def parseConvNodes(json: JValue, inputShape: Seq[Int]): Seq[ModelNode] = {
    val name = string(json, "name")
    val attributes = json \ "attributes"

    val input = parseQuantizedTensor(json \ "input")
    val weight = parseParameterSpec(json \ "weight")
    val bias = parseParameterSpec(json \ "bias")
    val accumulator = parseAccumulator(json \ "accumulator")

    val activation = optionalString(json, "activation")
    val requantization = optionalRequantization(json \ "requantization")

    val output = parseQuantizedTensor(json \ "output")

    val accumulatorTensor = s"${name}_accumulator"

    val convOutput = {
      if (activation.isEmpty && requantization.isEmpty)
        output.tensor
      else
        accumulatorTensor
    }

    val convAttributes = ConvAttributes(intSeq(attributes, "dilations"), int(attributes, "group"),
      intSeq(attributes, "kernel_shape"), intSeq(attributes, "pads"), intSeq(attributes, "strides"))

    val outputShape = convOutputShape(inputShape, weight.shape, convAttributes)

    val conv = ConvNode(name, input, weight, bias, accumulator, convOutput, outputShape, convAttributes)
    var currentTensor = conv.outputTensor

    val extraNodes = scala.collection.mutable.ArrayBuffer.empty[ModelNode]

    activation.foreach {
      case value if value.equalsIgnoreCase("relu") =>
        val activationOutput =
          if (requantization.isDefined)
            s"${name}_relu"
          else
            output.tensor

        extraNodes += ReLUNode(s"$name/ReLU", currentTensor, activationOutput)
        currentTensor = activationOutput

      case other =>
        throw new IllegalArgumentException(s"Unsupported activation '$other' in node '$name'")
    }

    requantization.foreach { info =>
      extraNodes += RequantizeNode(s"$name/Requantize", currentTensor, output, info)
    }

    Seq(conv) ++ extraNodes
  }

  private def parseFlattenNode(json: JValue, inputShape: Seq[Int]): FlattenNode = {
    val attributes = json \ "attributes"

    val axis = int(attributes, "axis")
    require(axis == 1, s"Flatten currently supports axis=1, found $axis")

    val outputShape = Seq(inputShape.product)

    FlattenNode(string(json, "name"), string(json, "input"), string(json, "output"), outputShape, FlattenAttributes(int(attributes, "axis")))
  }

  private def parseLinearNodes(json: JValue, inputShape: Seq[Int]): Seq[ModelNode] = {
    val name = string(json, "name")
    val attributes = json \ "attributes"

    val input = parseQuantizedTensor(json \ "input")
    val weight = parseParameterSpec(json \ "weight")
    val bias = parseParameterSpec(json \ "bias")
    val accumulator = parseAccumulator(json \ "accumulator")

    val activation = optionalString(json, "activation")
    val requantization = optionalRequantization(json \ "requantization")
    val output = parseQuantizedTensor(json \ "output")

    val accumulatorTensor = s"${name}_accumulator"

    val linearOutput =
      if (activation.isEmpty && requantization.isEmpty)
        output.tensor
      else
        accumulatorTensor

    val linearAttributes = LinearAttributes(double(attributes, "alpha"), double(attributes, "beta"), int(attributes, "transB"))

    require(weight.shape.length == 2, s"Linear '$name' expects weights [OF,IF], got ${weight.shape.mkString("[", ", ", "]")}")
    require(inputShape.length == 1, s"Linear '$name' expects input [features], got ${inputShape.mkString("[", ", ", "]")}")
    require(inputShape.head == weight.shape(1), s"Linear '$name' expects ${weight.shape(1)} input features, " + s"got ${inputShape.head}")

    val outputShape = Seq(weight.shape(0))

    val linear = LinearNode(name, input, weight, bias, accumulator, linearOutput, outputShape, linearAttributes)

    var currentTensor = linear.outputTensor

    val extraNodes = scala.collection.mutable.ArrayBuffer.empty[ModelNode]

    activation.foreach {
      case value if value.equalsIgnoreCase("relu") =>
        val activationOutput =
          if (requantization.isDefined)
            s"${name}_relu"
          else
            output.tensor

        extraNodes += ReLUNode(s"$name/ReLU", currentTensor, activationOutput)
        currentTensor = activationOutput
      case other => throw new IllegalArgumentException(s"Unsupported activation '$other' in node '$name'")
    }

    requantization.foreach { info => extraNodes += RequantizeNode(s"$name/Requantize", currentTensor, output, info) }
    Seq(linear) ++ extraNodes
  }

  private def parseMaxPoolNode(json: JValue, inputShape: Seq[Int]): MaxPoolNode = {
    val name = string(json, "name")
    val input = parseQuantizedTensor(json \ "input")
    val output = parseQuantizedTensor(json \ "output")
    val attributes = json \ "attributes"

    require(inputShape.length == 3, s"MaxPool '$name' expects input shape [C, H, W], got ${inputShape.mkString("[", ", ", "]")}")

    val kernelShape = intSeq(attributes, "kernel_shape")
    val strides = intSeq(attributes, "strides")
    val pads = intSeq(attributes, "pads")

    require(kernelShape.length == 2, s"MaxPool '$name' expects kernel_shape [KH, KW], got $kernelShape")
    require(strides.length == 2, s"MaxPool '$name' expects strides [SH, SW], got $strides")
    require(pads.length == 4, s"MaxPool '$name' expects pads [top, left, bottom, right], got $pads")
    require(kernelShape.forall(_ > 0), s"MaxPool '$name' kernel dimensions must be positive")
    require(strides.forall(_ > 0), s"MaxPool '$name' strides must be positive")
    require(pads.forall(_ >= 0), s"MaxPool '$name' padding must be non-negative")

    val channels = inputShape(0)
    val inputHeight = inputShape(1)
    val inputWidth = inputShape(2)
    val kernelHeight = kernelShape(0)
    val kernelWidth = kernelShape(1)
    val strideHeight = strides(0)
    val strideWidth = strides(1)
    val padTop = pads(0)
    val padLeft = pads(1)
    val padBottom = pads(2)
    val padRight = pads(3)
    val outputHeight = (inputHeight + padTop + padBottom - kernelHeight) / strideHeight + 1
    val outputWidth = (inputWidth + padLeft + padRight - kernelWidth) / strideWidth + 1

    require(outputHeight > 0 && outputWidth > 0, s"MaxPool '$name' produces invalid output shape [$channels, $outputHeight, $outputWidth]")

    val outputShape = Seq(channels, outputHeight, outputWidth)
    MaxPoolNode(name, input, output, outputShape, MaxPoolAttributes(kernelShape, pads, strides))
  }

  private def parseReshapeNode(json: JValue, inputShape: Seq[Int]): ReshapeNode = {
    val targetShape = intSeq(json, "shape")
    val attributes = json \ "attributes"

    val allowZero = (attributes \ "allowzero") match {
      case JInt(value) => value.toInt
      case JNothing | JNull => 0
      case other => throw new IllegalArgumentException(s"Expected integer 'allowzero', found $other")
    }

    val outputShape = resolveReshapeShape(inputShape, targetShape, allowZero)

    ReshapeNode(string(json, "name"), string(json, "input"), string(json, "output"), targetShape, outputShape, allowZero)
  }

  private def parseSoftmaxNode(json: JValue, inputShape: Seq[Int]): SoftmaxNode = {
    val name = string(json, "name")
    val input = parseQuantizedTensor(json \ "input")
    val output = parseQuantizedTensor(json \ "output")
    val attributes = json \ "attributes"
    val inputAxis = int(attributes, "axis")
    val inputRank = inputShape.length + 1
    val normalizedAxis = if (inputAxis < 0) inputAxis + inputRank else inputAxis

    require(normalizedAxis > 0 && normalizedAxis < inputRank, s"SoftMax '$name' cannot operate over the batch dimension: axis=$inputAxis")

    val axis = normalizedAxis - 1

    SoftmaxNode(name, input, output, inputShape, SoftmaxAttributes(axis))
  }

  private def parseTanhNode(json: JValue, inputShape: Seq[Int]): TanhNode = {
    val input = parseQuantizedTensor(json \ "input")
    val output = parseQuantizedTensor(json \ "output")
    TanhNode(string(json, "name"), input, output, inputShape)
  }

  // ==========================================================================
  // Tensor metadata
  // ==========================================================================

  private def parseQuantizedTensor(json: JValue): QuantizedTensorSpec =
    QuantizedTensorSpec(string(json, "tensor"), string(json, "type"), int(json, "bits"),
      boolean(json, "signed"), double(json, "scale"), int(json, "zero_point"))

  private def parseParameterSpec(json: JValue): ParameterSpec =
    ParameterSpec(string(json, "name"), string(json, "file"), intSeq(json, "shape"), int(json, "elements"),
      string(json, "type"), int(json, "bits"), boolean(json, "signed"), double(json, "scale"), int(json, "zero_point"))

  private def parseAccumulator(json: JValue): AccumulatorSpec =
    AccumulatorSpec(string(json, "type"), int(json, "bits"), boolean(json, "signed"), double(json, "scale"))

  private def parseRequantization(json: JValue): RequantizationParams =
    RequantizationParams(double(json, "scale"))

  // ==========================================================================
  // Model I/O
  // ==========================================================================

  private def parseModelPort(json: JValue): ModelPort =
    ModelPort(string(json, "name"), intSeq(json, "shape"), string(json, "type"), optionalString(json, "tensor"))

  // ==========================================================================
  // Quantization
  // ==========================================================================

  private def parseQuantization(json: JValue): Map[String, QuantizationParams] =
    json match {
      case JObject(fields) =>
        fields.map {
          case (name, value) =>
            name -> QuantizationParams(double(value, "scale"), int(value, "zero_point"), string(value, "type"))
        }.toMap
      case JNothing | JNull => Map.empty
      case other => throw new IllegalArgumentException(s"Expected quantization object, found: $other")
    }

  private def optionalRequantization(json: JValue): Option[RequantizationParams] =
    json match {
      case JNothing | JNull => None
      case value: JObject => Some(parseRequantization(value))
      case other => throw new IllegalArgumentException(s"Expected optional requantization object, found: $other")
    }

  // ==========================================================================
  // Parameters
  // ==========================================================================

  private def parseParameters(json: JValue, modelDirectory: Path): Map[String, ParameterData] =
    json match {
      case JObject(fields) =>
        fields.map { case (name, value) =>
          val file = string(value, "file")
          val shape = intSeq(value, "shape")
          val elements = int(value, "elements")
          val bits = int(value, "bits")
          val signed = boolean(value, "signed")
          val scale = double(value, "scale")
          val zeroPoint = int(value, "zero_point")
          val parameterPath = modelDirectory.resolve(file).normalize()
          val values = loadHex(parameterPath, bits, signed)

          require(values.length == elements, s"$name expected $elements values, found ${values.length}")
          require(shape.product == elements, s"$name shape ${shape.mkString("[", ", ", "]")} contains ${shape.product} elements, JSON specifies $elements")

          name -> ParameterData(name, parameterPath, shape, bits, signed, scale, zeroPoint, values)
        }.toMap
      case other => throw new IllegalArgumentException(s"Expected parameters object, found: $other")
    }

  // ==========================================================================
  // HEX
  // ==========================================================================

  private def loadHex(path: Path, bits: Int, signed: Boolean): Vector[BigInt] = {
    require(Files.exists(path), s"HEX file not found: $path")
    require(bits > 0, s"Invalid bit width: $bits")
    val source = Source.fromFile(path.toFile, "UTF-8")

    try {
      source.getLines().map(_.trim).filter(_.nonEmpty).filterNot(_.startsWith("#")).map { line =>
        val cleaned = line.stripPrefix("0x").stripPrefix("0X")
        val raw = BigInt(cleaned, 16)
        val modulus = BigInt(1) << bits

        require(raw >= 0 && raw < modulus, s"Value '$line' in $path does not fit in $bits bits")

        if (signed && raw.testBit(bits - 1))
          raw - modulus
        else
          raw
      }.toVector
    } finally {
      source.close()
    }
  }

  // ==========================================================================
  // JSON helpers
  // ==========================================================================

  private def string(json: JValue, field: String): String = (json \ field).extract[String]

  private def optionalString(json: JValue, field: String): Option[String] =
    (json \ field) match {
      case JString(value) => Some(value)
      case JNull | JNothing => None
      case other => throw new IllegalArgumentException(s"Expected optional string '$field', found $other")
    }

  private def int(json: JValue, field: String): Int =
    (json \ field).extract[Int]

  private def double(json: JValue, field: String): Double =
    (json \ field).extract[Double]

  private def boolean(json: JValue, field: String): Boolean =
    (json \ field).extract[Boolean]

  private def intSeq(json: JValue, field: String): Seq[Int] =
    (json \ field).extract[List[Int]]

  private def array(json: JValue, field: String): Seq[JValue] =
    (json \ field) match {
      case JArray(values) => values
      case JNothing | JNull => Seq.empty
      case other => throw new IllegalArgumentException(s"Expected array '$field', found $other")
    }

  private def nodeTensor(json: JValue, field: String): String =
    (json \ field) match {
      case JString(value) => value
      case value: JObject => string(value, "tensor")
      case other => throw new IllegalArgumentException(s"Expected tensor reference '$field', found: $other")
    }
}
