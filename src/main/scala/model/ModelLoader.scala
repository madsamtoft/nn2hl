package model

import java.nio.file.{Files, Path, Paths}
import scala.io.Source

import org.json4s._
import org.json4s.native.JsonMethods._

object ModelLoader {

  implicit private val formats: Formats = DefaultFormats

  def load(modelName: String): QuantizedModel = {
    val modelPath =
      Paths
        .get("artifacts", modelName, "model.json")
        .toAbsolutePath
        .normalize()

    loadFrom(modelPath)
  }

  def loadFrom(modelPath: Path): QuantizedModel = {
    require(
      Files.exists(modelPath),
      s"Model JSON not found: $modelPath"
    )

    val source =
      Source.fromFile(modelPath.toFile, "UTF-8")

    val json =
      try {
        parse(source.mkString)
      } finally {
        source.close()
      }

    val modelDirectory =
      modelPath.getParent

    val name =
      string(json, "name")

    val sourceFile =
      string(json, "source")

    val parameterFormatJson =
      json \ "parameter_format"

    val parameterFormat =
      ParameterFormat(
        encoding = string(parameterFormatJson, "encoding"),
        valuesPerLine = int(parameterFormatJson, "values_per_line")
      )

    val inputs =
      array(json, "inputs").map(parseModelIO)

    val outputs =
      array(json, "outputs").map(parseModelIO)

    val nodes =
      array(json, "nodes")
        .map(parseNode)
        .sortBy(_.index)

    val quantization =
      parseQuantization(
        json \ "quantization"
      )

    val parameters =
      parseParameters(
        json \ "parameters",
        modelDirectory
      )

    new QuantizedModel(
      name = name,
      source = sourceFile,
      parameterFormat = parameterFormat,
      inputs = inputs,
      outputs = outputs,
      nodes = nodes,
      quantization = quantization,
      parameters = parameters
    )
  }

  // ==========================================================================
  // Graph
  // ==========================================================================

  private def parseNode(json: JValue): ModelNode = {
    string(json, "type") match {
      case "Conv" =>
        parseConvNode(json)

      case "Flatten" =>
        parseFlattenNode(json)

      case "Reshape" =>
        parseReshapeNode(json)

      case "Linear" =>
        parseLinearNode(json)

      case other =>
        throw new IllegalArgumentException(
          s"Unsupported model node type: '$other'"
        )
    }
  }

  private def parseConvNode(json: JValue): ConvNode = {
    val attributes =
      json \ "attributes"

    ConvNode(
      index = int(json, "index"),
      name = string(json, "name"),

      input =
        parseQuantizedTensor(
          json \ "input"
        ),

      weight =
        parseParameterRef(
          json \ "weight"
        ),

      bias =
        parseParameterRef(
          json \ "bias"
        ),

      accumulator =
        parseAccumulator(
          json \ "accumulator"
        ),

      activation =
        optionalString(
          json,
          "activation"
        ),

      requantization =
        parseRequantization(
          json \ "requantization"
        ),

      output =
        parseQuantizedTensor(
          json \ "output"
        ),

      attributes =
        ConvAttributes(
          dilations = intSeq(attributes, "dilations"),
          group = int(attributes, "group"),
          kernelShape = intSeq(attributes, "kernel_shape"),
          pads = intSeq(attributes, "pads"),
          strides = intSeq(attributes, "strides")
        )
    )
  }

  private def parseFlattenNode(json: JValue): FlattenNode = {
    val attributes =
      json \ "attributes"

    FlattenNode(
      index = int(json, "index"),
      name = string(json, "name"),
      input = string(json, "input"),
      output = string(json, "output"),

      attributes =
        FlattenAttributes(
          axis = int(attributes, "axis")
        )
    )
  }

  private def parseReshapeNode(json: JValue): ReshapeNode =
    ReshapeNode(
      index = int(json, "index"),
      name = string(json, "name"),
      input = string(json, "input"),
      output = string(json, "output"),
      shape = intSeq(json, "shape")
    )

  private def parseLinearNode(json: JValue): LinearNode = {
    val attributes =
      json \ "attributes"

    LinearNode(
      index = int(json, "index"),
      name = string(json, "name"),

      input =
        parseQuantizedTensor(
          json \ "input"
        ),

      weight =
        parseParameterRef(
          json \ "weight"
        ),

      bias =
        parseParameterRef(
          json \ "bias"
        ),

      accumulator =
        parseAccumulator(
          json \ "accumulator"
        ),

      activation =
        optionalString(
          json,
          "activation"
        ),

      requantization =
        parseRequantization(
          json \ "requantization"
        ),

      output =
        parseQuantizedTensor(
          json \ "output"
        ),

      attributes =
        LinearAttributes(
          alpha = double(attributes, "alpha"),
          beta = double(attributes, "beta"),
          transB = int(attributes, "transB")
        )
    )
  }

  // ==========================================================================
  // Tensor metadata
  // ==========================================================================

  private def parseQuantizedTensor(
                                    json: JValue
                                  ): QuantizedTensor =
    QuantizedTensor(
      tensor = string(json, "tensor"),
      dataType = string(json, "type"),
      bits = int(json, "bits"),
      signed = boolean(json, "signed"),
      scale = double(json, "scale"),
      zeroPoint = int(json, "zero_point")
    )

  private def parseParameterRef(
                                 json: JValue
                               ): ParameterRef =
    ParameterRef(
      name = string(json, "name"),
      file = string(json, "file"),
      shape = intSeq(json, "shape"),
      elements = int(json, "elements"),
      dataType = string(json, "type"),
      bits = int(json, "bits"),
      signed = boolean(json, "signed"),
      scale = double(json, "scale"),
      zeroPoint = int(json, "zero_point")
    )

  private def parseAccumulator(
                                json: JValue
                              ): AccumulatorInfo =
    AccumulatorInfo(
      dataType = string(json, "type"),
      bits = int(json, "bits"),
      signed = boolean(json, "signed"),
      scale = double(json, "scale")
    )

  private def parseRequantization(
                                   json: JValue
                                 ): RequantizationInfo =
    RequantizationInfo(
      scale = double(json, "scale")
    )

  // ==========================================================================
  // Model I/O
  // ==========================================================================

  private def parseModelIO(
                            json: JValue
                          ): ModelIO =
    ModelIO(
      name = string(json, "name"),
      shape = intSeq(json, "shape"),
      dataType = string(json, "type"),
      tensor = optionalString(json, "tensor")
    )

  // ==========================================================================
  // Quantization
  // ==========================================================================

  private def parseQuantization(
                                 json: JValue
                               ): Map[String, QuantizationInfo] =
    json match {

      case JObject(fields) =>
        fields.map { case (name, value) =>
          name ->
            QuantizationInfo(
              scale = double(value, "scale"),
              zeroPoint = int(value, "zero_point"),
              dataType = string(value, "type")
            )
        }.toMap

      case JNothing | JNull =>
        Map.empty

      case other =>
        throw new IllegalArgumentException(
          s"Expected quantization object, found: $other"
        )
    }

  // ==========================================================================
  // Parameters
  // ==========================================================================

  private def parseParameters(
                               json: JValue,
                               modelDirectory: Path
                             ): Map[String, QuantizedParameter] =
    json match {

      case JObject(fields) =>
        fields.map { case (name, value) =>

          val file =
            string(value, "file")

          val shape =
            intSeq(value, "shape")

          val elements =
            int(value, "elements")

          val bits =
            int(value, "bits")

          val signed =
            boolean(value, "signed")

          val scale =
            double(value, "scale")

          val zeroPoint =
            int(value, "zero_point")

          val parameterPath =
            modelDirectory
              .resolve(file)
              .normalize()

          val values =
            loadHex(
              parameterPath,
              bits,
              signed
            )

          require(
            values.length == elements,
            s"$name expected $elements values, found ${values.length}"
          )

          require(
            shape.product == elements,
            s"$name shape ${shape.mkString("[", ", ", "]")} contains ${shape.product} elements, JSON specifies $elements"
          )

          name ->
            QuantizedParameter(
              name = name,
              file = parameterPath,
              shape = shape,
              bits = bits,
              signed = signed,
              scale = scale,
              zeroPoint = zeroPoint,
              values = values
            )
        }.toMap

      case other =>
        throw new IllegalArgumentException(
          s"Expected parameters object, found: $other"
        )
    }

  // ==========================================================================
  // HEX
  // ==========================================================================

  private def loadHex(
                       path: Path,
                       bits: Int,
                       signed: Boolean
                     ): Vector[BigInt] = {

    require(
      Files.exists(path),
      s"HEX file not found: $path"
    )

    require(
      bits > 0,
      s"Invalid bit width: $bits"
    )

    val source =
      Source.fromFile(
        path.toFile,
        "UTF-8"
      )

    try {
      source
        .getLines()
        .map(_.trim)
        .filter(_.nonEmpty)
        .filterNot(_.startsWith("#"))
        .map { line =>

          val cleaned =
            line
              .stripPrefix("0x")
              .stripPrefix("0X")

          val raw =
            BigInt(cleaned, 16)

          val modulus =
            BigInt(1) << bits

          require(
            raw >= 0 && raw < modulus,
            s"Value '$line' in $path does not fit in $bits bits"
          )

          if (signed && raw.testBit(bits - 1))
            raw - modulus
          else
            raw
        }
        .toVector

    } finally {
      source.close()
    }
  }

  // ==========================================================================
  // JSON helpers
  // ==========================================================================

  private def string(
                      json: JValue,
                      field: String
                    ): String =
    (json \ field).extract[String]

  private def optionalString(
                              json: JValue,
                              field: String
                            ): Option[String] =
    (json \ field) match {
      case JString(value) =>
        Some(value)

      case JNull | JNothing =>
        None

      case other =>
        throw new IllegalArgumentException(
          s"Expected optional string '$field', found $other"
        )
    }

  private def int(
                   json: JValue,
                   field: String
                 ): Int =
    (json \ field).extract[Int]

  private def double(
                      json: JValue,
                      field: String
                    ): Double =
    (json \ field).extract[Double]

  private def boolean(
                       json: JValue,
                       field: String
                     ): Boolean =
    (json \ field).extract[Boolean]

  private def intSeq(
                      json: JValue,
                      field: String
                    ): Seq[Int] =
    (json \ field).extract[List[Int]]

  private def array(
                     json: JValue,
                     field: String
                   ): Seq[JValue] =
    (json \ field) match {
      case JArray(values) =>
        values

      case JNothing | JNull =>
        Seq.empty

      case other =>
        throw new IllegalArgumentException(
          s"Expected array '$field', found $other"
        )
    }
}