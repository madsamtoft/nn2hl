package model

import java.nio.file.Path

case class QuantizedParameter(
                               name: String,
                               file: Path,
                               shape: Seq[Int],
                               bits: Int,
                               signed: Boolean,
                               scale: Double,
                               zeroPoint: Int,
                               values: Vector[BigInt]
                             ) {

  require(
    values.length == shape.product,
    s"$name: expected ${shape.product} values, found ${values.length}"
  )

  def apply(indices: Int*): BigInt = {
    require(
      indices.length == shape.length,
      s"$name expects ${shape.length} indices, received ${indices.length}"
    )

    indices.zip(shape).foreach { case (index, size) =>
      require(
        index >= 0 && index < size,
        s"$name index $index outside dimension size $size"
      )
    }

    val offset =
      indices.indices.map { i =>
        indices(i) * shape.drop(i + 1).product
      }.sum

    values(offset)
  }
}