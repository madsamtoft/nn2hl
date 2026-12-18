package config

/** Fixed-point precision used by generated model hardware and its references.
  *
  * Make-based workflows provide these values through JVM properties.  Scala
  * callers can pass an instance explicitly, while the defaults keep direct
  * elaboration usable without Make.
  */
final case class NumericalPrecision(requantizeFractionalBits: Int, softmaxFractionalBits: Int) {
  require(requantizeFractionalBits >= 2,
    s"Requantize fractional bits must be at least 2, got $requantizeFractionalBits")
  require(softmaxFractionalBits > 0 && softmaxFractionalBits <= 52,
    s"Softmax fractional bits must be in [1, 52], got $softmaxFractionalBits")
}

object NumericalPrecision {
  val Default: NumericalPrecision = NumericalPrecision(
    requantizeFractionalBits = 32,
    softmaxFractionalBits = 24
  )

  private def integerProperty(name: String, default: Int): Int =
    sys.props.get(name).map { value =>
      try value.toInt
      catch {
        case _: NumberFormatException =>
          throw new IllegalArgumentException(s"$name must be an integer, got '$value'")
      }
    }.getOrElse(default)

  def fromSystemProperties: NumericalPrecision = NumericalPrecision(
    requantizeFractionalBits = integerProperty("requantizeFractionalBits", Default.requantizeFractionalBits),
    softmaxFractionalBits = integerProperty("softmaxFractionalBits", Default.softmaxFractionalBits)
  )
}

object HardwareConfig {
  private[config] def binaryProperty(name: String): Boolean = sys.props.getOrElse(name, "0") match {
    case "0" => false
    case "1" => true
    case value => throw new IllegalArgumentException(s"$name must be 0 or 1: $value")
  }

  def dualPortEnabled: Boolean = binaryProperty("nn2hl.dualPortActivation")

  val activationBitWidth: Int = 8
  val weightBitWidth: Int = 8
  val biasBitWidth: Int = 32
  val accumulatorBitWidth: Int = 32
}
