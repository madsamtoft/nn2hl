import chisel3._

import operators._

object ModelBuilder {
  private def buildActivation(
                               input: Data,
                               shape: Seq[Int],
                               activation: Option[String]
                             ): Data =
    activation match {
      case None =>
        input

      case Some("ReLU") =>
        val relu = Module(new ReLu(shape))
        relu.io.in := input
        relu.io.out

      case Some(other) =>
        throw new IllegalArgumentException(
          s"Unsupported activation: $other"
        )
    }
}
