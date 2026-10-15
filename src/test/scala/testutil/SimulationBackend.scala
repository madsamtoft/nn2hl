package testutil

import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import firrtl.annotations.Annotation

/** Native Verilator is optional; the bundled Scala simulator is the default. */
object SimulationBackend {
  // ChiselTest 0.6.2 force-includes V<top>.h before Verilator's PCH. GCC
  // cannot load that PCH after parsing the first header, and the fallback
  // .fast/.slow text headers do not exist. Aggregate C++ builds avoid this
  // incompatible PCH path without changing RTL, tracing, or assertions.
  private val aggregateBuildFlags = Seq(
    "--output-split", "0", "--output-split-cfuncs", "0", "--output-split-ctrace", "0"
  )

  def select(annotations: Seq[Annotation]): Seq[Annotation] = {
    sys.props.getOrElse("simulator", "treadle") match {
      case "verilator" =>
        val existingFlags = annotations.collectFirst { case VerilatorFlags(flags) => flags }.getOrElse(Seq.empty)
        // Last option wins, including over suites that explicitly request splitting.
        annotations.filterNot {
          case VerilatorBackendAnnotation => true
          case _: VerilatorFlags => true
          case _ => false
        } ++ Seq(VerilatorBackendAnnotation, VerilatorFlags(existingFlags ++ aggregateBuildFlags))
      case "treadle" => annotations.filterNot {
        case VerilatorBackendAnnotation => true
        case _: VerilatorFlags => true
        case _ => false
      }
      case other => throw new IllegalArgumentException(s"Unknown simulator: $other")
    }
  }
}
