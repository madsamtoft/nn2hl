package testutil

import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import firrtl.annotations.Annotation

/** Native Verilator is optional; the bundled Scala simulator is the default. */
object SimulationBackend {
  def select(annotations: Seq[Annotation]): Seq[Annotation] = {
    sys.props.getOrElse("simulator", "treadle") match {
      case "verilator" => annotations
      case "treadle" => annotations.filterNot {
        case VerilatorBackendAnnotation => true
        case _: VerilatorFlags => true
        case _ => false
      }
      case other => throw new IllegalArgumentException(s"Unknown simulator: $other")
    }
  }
}
