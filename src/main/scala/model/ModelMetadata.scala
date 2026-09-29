package model

case class ParameterFormat(encoding: String, valuesPerLine: Int)

case class ModelPort(name: String, shape: Seq[Int], dataType: String, tensor: Option[String])

case class QuantizationParams(scale: Double, zeroPoint: Int, dataType: String)

case class QuantizedTensorSpec(tensor: String, dataType: String, bits: Int, signed: Boolean,
                               scale: Double, zeroPoint: Int)

case class ParameterSpec(name: String, file: String, shape: Seq[Int], elements: Int, dataType: String,
                         bits: Int, signed: Boolean, scale: Double, zeroPoint: Int)

case class AccumulatorSpec(dataType: String, bits: Int, signed: Boolean, scale: Double)

case class RequantizationParams(scale: Double)