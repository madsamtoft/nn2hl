package model

case class ParameterFormat(
                            encoding: String,
                            valuesPerLine: Int
                          )

case class ModelIO(
                    name: String,
                    shape: Seq[Int],
                    dataType: String,
                    tensor: Option[String]
                  )

case class QuantizationInfo(
                             scale: Double,
                             zeroPoint: Int,
                             dataType: String
                           )

case class QuantizedTensor(
                            tensor: String,
                            dataType: String,
                            bits: Int,
                            signed: Boolean,
                            scale: Double,
                            zeroPoint: Int
                          )

case class ParameterRef(
                         name: String,
                         file: String,
                         shape: Seq[Int],
                         elements: Int,
                         dataType: String,
                         bits: Int,
                         signed: Boolean,
                         scale: Double,
                         zeroPoint: Int
                       )

case class AccumulatorInfo(
                            dataType: String,
                            bits: Int,
                            signed: Boolean,
                            scale: Double
                          )

case class RequantizationInfo(
                               scale: Double
                             )