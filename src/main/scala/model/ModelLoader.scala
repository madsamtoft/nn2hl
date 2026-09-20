package model

import java.nio.file.{Files, Path, Paths}
import scala.io.Source

import org.json4s._
import org.json4s.native.JsonMethods._

object ModelLoader {

  implicit private val formats: Formats = DefaultFormats

  private def orderNodes(nodes: Seq[ModelNode], modelInputs: Set[String]): Seq[ModelNode] = {
    def visit(remaining: Seq[ModelNode], available: Set[String], ordered: Vector[ModelNode]): Vector[ModelNode] = {
      if (remaining.isEmpty) {
        ordered
      } else {
        val ready = remaining.filter(node => available.contains(node.inputTensor))
        require(ready.nonEmpty, s"Could not resolve model graph. Remaining nodes: ${
          remaining.map(node => s"${node.name} <- ${node.inputTensor}").mkString(", ")}")
        val produced = ready.map(_.outputTensor).toSet
        visit(remaining.filterNot(ready.contains), available ++ produced, ordered ++ ready)
      }
    }

    visit(remaining = nodes, available = modelInputs, ordered = Vector.empty)
  }

  def load(modelName: String): QuantizedModel = {
    val modelPath = Paths.get("artifacts", modelName, "model.json").toAbsolutePath.normalize()
    loadFrom(modelPath)
  }

  def loadFrom(modelPath: Path): QuantizedModel = {
    require(Files.exists(modelPath), s"Model JSON not found: $modelPath")
    val source = Source.fromFile(modelPath.toFile, "UTF-8")
    val json = try { parse(source.mkString) } finally { source.close() }

    val modelDirectory = modelPath.getParent

    val name = string(json, "name")
    val sourceFile = string(json, "source")
    val parameterFormatJson = json \ "parameter_format"

    val parameterFormat = ParameterFormat(string(parameterFormatJson, "encoding"), int(parameterFormatJson, "values_per_line"))
    val inputs = array(json, "inputs").map(parseModelIO)
    val outputs = array(json, "outputs").map(parseModelIO)
    val expandedNodes = array(json, "nodes").flatMap(parseNode)
    val nodes = orderNodes(expandedNodes, modelInputs = inputs.map(_.name).toSet)
    val quantization = parseQuantization(json \ "quantization")
    val parameters = parseParameters(json \ "parameters", modelDirectory)

    new QuantizedModel(name, sourceFile, parameterFormat, inputs, outputs, nodes, quantization, parameters)
  }

  // ==========================================================================
  // Graph
  // ==========================================================================

  private def parseNode(json: JValue): Seq[ModelNode] =
    string(json, "type") match {
      case "Conv" => parseConvNodes(json)
      case "Flatten" => Seq(parseFlattenNode(json))
      case "Reshape" => Seq(parseReshapeNode(json))
      case "Linear" => parseLinearNodes(json)
      case other => throw new IllegalArgumentException(s"Unsupported model node type: '$other'")
    }

  private def parseConvNodes(json: JValue): Seq[ModelNode] = {
    val name = string(json, "name")
    val attributes = json \ "attributes"

    val input = parseQuantizedTensor(json \ "input")
    val weight = parseParameterRef(json \ "weight")
    val bias = parseParameterRef(json \ "bias")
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

    val conv = ConvNode(name, input, weight, bias, accumulator, convOutput, convAttributes)
    var currentTensor = conv.outputTensor

    val extraNodes = scala.collection.mutable.ArrayBuffer.empty[ModelNode]

    activation.foreach {
      case value if value.equalsIgnoreCase("relu") =>
        val activationOutput =
          if (requantization.isDefined)
            s"${name}_relu"
          else
            output.tensor

        extraNodes += ReLuNode(s"$name/ReLU", currentTensor, activationOutput)
        currentTensor = activationOutput

      case other =>
        throw new IllegalArgumentException(s"Unsupported activation '$other' in node '$name'")
    }

    requantization.foreach { info =>
      extraNodes += RequantizeNode(s"$name/Requantize", currentTensor, output, info)
    }

    Seq(conv) ++ extraNodes
  }

  private def parseFlattenNode(json: JValue): FlattenNode = {
    val attributes = json \ "attributes"
    FlattenNode(string(json, "name"), string(json, "input"), string(json, "output"), FlattenAttributes(int(attributes, "axis")))
  }

  private def parseReshapeNode(json: JValue): ReshapeNode =
    ReshapeNode(string(json, "name"), string(json, "input"), string(json, "output"), intSeq(json, "shape"))

  private def parseLinearNodes(json: JValue): Seq[ModelNode] = {
    val name = string(json, "name")
    val attributes = json \ "attributes"

    val input = parseQuantizedTensor(json \ "input")
    val weight = parseParameterRef(json \ "weight")
    val bias = parseParameterRef(json \ "bias")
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

    val linear = LinearNode(name, input, weight, bias, accumulator, linearOutput, linearAttributes)

    var currentTensor = linear.outputTensor

    val extraNodes =scala.collection.mutable.ArrayBuffer.empty[ModelNode]

    activation.foreach {
      case value if value.equalsIgnoreCase("relu") =>
        val activationOutput =
          if (requantization.isDefined)
            s"${name}_relu"
          else
            output.tensor

        extraNodes +=ReLuNode(s"$name/ReLU", currentTensor, activationOutput)
        currentTensor = activationOutput
      case other => throw new IllegalArgumentException(s"Unsupported activation '$other' in node '$name'")
    }

    requantization.foreach { info =>extraNodes += RequantizeNode(s"$name/Requantize", currentTensor, output, info) }
    Seq(linear) ++ extraNodes
  }

  // ==========================================================================
  // Tensor metadata
  // ==========================================================================

  private def parseQuantizedTensor(json: JValue): QuantizedTensor =
    QuantizedTensor(string(json, "tensor"), string(json, "type"), int(json, "bits"),
      boolean(json, "signed"), double(json, "scale"), int(json, "zero_point"))

  private def parseParameterRef(json: JValue): ParameterRef =
    ParameterRef(string(json, "name"), string(json, "file"), intSeq(json, "shape"), int(json, "elements"),
      string(json, "type"), int(json, "bits"), boolean(json, "signed"), double(json, "scale"), int(json, "zero_point"))

  private def parseAccumulator(json: JValue): AccumulatorInfo =
    AccumulatorInfo(string(json, "type"), int(json, "bits"), boolean(json, "signed"), double(json, "scale"))

  private def parseRequantization(json: JValue): RequantizationInfo =
    RequantizationInfo(double(json, "scale"))

  // ==========================================================================
  // Model I/O
  // ==========================================================================

  private def parseModelIO(json: JValue): ModelIO =
    ModelIO(string(json, "name"), intSeq(json, "shape"), string(json, "type"), optionalString(json, "tensor"))

  // ==========================================================================
  // Quantization
  // ==========================================================================

  private def parseQuantization(json: JValue): Map[String, QuantizationInfo] =
    json match {
      case JObject(fields) =>
        fields.map {
          case (name, value) =>
            name -> QuantizationInfo(double(value, "scale"), int(value, "zero_point"), string(value, "type"))
        }.toMap
      case JNothing | JNull => Map.empty
      case other => throw new IllegalArgumentException(s"Expected quantization object, found: $other")
    }

  private def optionalRequantization(json: JValue): Option[RequantizationInfo] =
    json match {
      case JNothing | JNull => None
      case value: JObject => Some(parseRequantization(value))
      case other => throw new IllegalArgumentException(s"Expected optional requantization object, found: $other")
    }

  // ==========================================================================
  // Parameters
  // ==========================================================================

  private def parseParameters(json: JValue, modelDirectory: Path): Map[String, QuantizedParameter] =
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

          name -> QuantizedParameter(name, parameterPath, shape, bits, signed, scale, zeroPoint, values)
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

  private def int(json: JValue, field: String): Int
    = (json \ field).extract[Int]

  private def double(json: JValue, field: String): Double
    = (json \ field).extract[Double]

  private def boolean(json: JValue, field: String): Boolean
    = (json \ field).extract[Boolean]

  private def intSeq(json: JValue, field: String): Seq[Int]
    = (json \ field).extract[List[Int]]

  private def array(json: JValue, field: String): Seq[JValue] =
    (json \ field) match {
      case JArray(values) => values
      case JNothing | JNull => Seq.empty
      case other => throw new IllegalArgumentException(s"Expected array '$field', found $other")
    }
}