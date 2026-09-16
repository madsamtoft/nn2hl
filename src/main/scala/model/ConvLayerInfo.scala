package model

import scala.io.Source
import org.json4s._
import org.json4s.native.JsonMethods._

/** One layer in the sequential ConvMAC program. All zero points are zero.
  * pixelX/pixelY describe input width/height. Weights use flattened
  * [output channel][input channel][kernel row][kernel column] order.
  */
case class ConvLayerInfo(
  name: String,
  inChannels: Int,
  outChannels: Int,
  pixelX: Int,
  pixelY: Int,
  kernelSize: Int,
  stride: Int = 1,
  padding: Int = 0,
  weights: Vector[BigInt],
  bias: Vector[BigInt],
  requantizationScale: Double = 1.0,
  relu: Boolean = false
) {
  private def checkedSize(value: BigInt, description: String): Int = {
    require(value > 0 && value.isValidInt, s"$name: invalid $description: $value")
    value.toInt
  }

  def outputHeight: Int = {
    require(stride > 0, s"$name: stride must be positive")
    checkedSize((BigInt(pixelY) + 2 * BigInt(padding) - kernelSize) / stride + 1, "output height")
  }

  def outputWidth: Int = {
    require(stride > 0, s"$name: stride must be positive")
    checkedSize((BigInt(pixelX) + 2 * BigInt(padding) - kernelSize) / stride + 1, "output width")
  }

  def inputElements: Int = checkedSize(BigInt(inChannels) * pixelY * pixelX, "input element count")
  def outputElements: Int = checkedSize(BigInt(outChannels) * outputHeight * outputWidth, "output element count")
  def weightElements: Int = checkedSize(BigInt(outChannels) * inChannels * kernelSize * kernelSize, "weight element count")
}

object ConvLayerInfo {
  private val layerFields = Set(
    "name", "inChannels", "outChannels", "pixelX", "pixelY", "kernelSize",
    "stride", "padding", "weights", "bias", "requantizationScale", "relu"
  )

  /** Read and validate a version-1 layer document before elaborating hardware. */
  def load(path: String): Vector[ConvLayerInfo] = {
    val source = Source.fromFile(path, "UTF-8")
    val json = try parse(source.mkString) finally source.close()
    checkFields(json, Set("schemaVersion", "layers"), "document")
    require(integer(json \ "schemaVersion", "schemaVersion") == 1, "Unsupported schemaVersion: expected 1")
    val layers = array(json \ "layers", "layers").map { entry =>
      checkFields(entry, layerFields, "layer")
      val name = entry \ "name" match {
        case JString(value) => value
        case _ => throw new IllegalArgumentException("Layer name must be a string")
      }
      ConvLayerInfo(
        name = name,
        inChannels = integer(entry \ "inChannels", s"$name.inChannels"),
        outChannels = integer(entry \ "outChannels", s"$name.outChannels"),
        pixelX = integer(entry \ "pixelX", s"$name.pixelX"),
        pixelY = integer(entry \ "pixelY", s"$name.pixelY"),
        kernelSize = integer(entry \ "kernelSize", s"$name.kernelSize"),
        stride = optionalInt(entry, "stride", 1),
        padding = optionalInt(entry, "padding", 0),
        weights = signedValues(entry \ "weights", s"$name.weights"),
        bias = signedValues(entry \ "bias", s"$name.bias"),
        requantizationScale = entry \ "requantizationScale" match {
          case JNothing => 1.0
          case JInt(value) => value.toDouble
          case JDouble(value) => value
          case JDecimal(value) => value.toDouble
          case _ => throw new IllegalArgumentException(s"$name.requantizationScale must be a number")
        },
        relu = entry \ "relu" match {
          case JNothing => false
          case JBool(value) => value
          case _ => throw new IllegalArgumentException(s"$name.relu must be a boolean")
        }
      )
    }
    validateProgram(layers)
    layers
  }

  /** Also validate configurations created directly in Scala. */
  def validateProgram(layers: Seq[ConvLayerInfo]): Unit = {
    require(layers.nonEmpty, "The convolution program must contain at least one layer")
    layers.foreach { layer =>
      import layer._
      require(name.trim.nonEmpty, "Layer name must not be empty")
      require(inChannels > 0 && outChannels > 0, s"$name: channel counts must be positive")
      require(pixelX > 0 && pixelY > 0, s"$name: pixel dimensions must be positive")
      require(kernelSize > 0 && stride > 0 && padding >= 0, s"$name: invalid kernel, stride, or padding")
      val paddedWidth = BigInt(pixelX) + 2 * BigInt(padding)
      val paddedHeight = BigInt(pixelY) + 2 * BigInt(padding)
      require(paddedWidth.isValidInt && paddedHeight.isValidInt, s"$name: padded dimensions exceed Int range")
      require(paddedWidth >= kernelSize && paddedHeight >= kernelSize, s"$name: kernel does not fit padded input")
      require(inputElements > 0 && outputElements > 0, s"$name: invalid tensor size")
      require(weights.size == weightElements, s"$name: expected $weightElements weights, found " + weights.size)
      require(bias.size == outChannels, s"$name: expected $outChannels bias values, found " + bias.size)
      require(weights.forall(v => v >= -128 && v <= 127), s"$name: weights must fit signed INT8")
      require(bias.forall(v => v >= BigInt(Int.MinValue) && v <= BigInt(Int.MaxValue)),
        s"$name: bias must fit signed INT32")
      val scaled = requantizationScale * (1L << 30).toDouble
      require(java.lang.Double.isFinite(requantizationScale) && requantizationScale > 0.0,
        s"$name: requantizationScale must be finite and positive")
      require(scaled < Long.MaxValue.toDouble && Math.round(scaled) > 0,
        s"$name: requantizationScale must produce a positive Q30 multiplier within Long range")
    }
    layers.zip(layers.drop(1)).foreach { case (previous, next) =>
      val connection = previous.name + " -> " + next.name
      require(previous.outChannels == next.inChannels,
        s"$connection: output/input channels do not match")
      require(previous.outputWidth == next.pixelX && previous.outputHeight == next.pixelY,
        s"$connection: output/input pixel dimensions do not match")
    }
  }

  private def checkFields(json: JValue, allowed: Set[String], description: String): Unit = json match {
    case JObject(fields) =>
      val names = fields.map(_._1)
      require(names.distinct.size == names.size, s"$description contains duplicate fields")
      val unexpected = names.filterNot(allowed.contains)
      require(unexpected.isEmpty, s"$description contains unsupported fields: " + unexpected.mkString(", "))
    case _ => throw new IllegalArgumentException(s"Expected $description object")
  }

  private def integer(json: JValue, description: String): Int = json match {
    case JInt(value) if value.isValidInt => value.toInt
    case _ => throw new IllegalArgumentException(s"$description must be an Int")
  }

  private def optionalInt(json: JValue, field: String, default: Int): Int = json \ field match {
    case JNothing => default
    case value => integer(value, field)
  }

  private def array(json: JValue, description: String): Vector[JValue] = json match {
    case JArray(values) => values.toVector
    case _ => throw new IllegalArgumentException(s"$description must be an array")
  }

  private def signedValues(json: JValue, description: String): Vector[BigInt] =
    array(json, description).map {
      case JInt(value) => value
      case _ => throw new IllegalArgumentException(s"$description must contain integers")
    }
}
