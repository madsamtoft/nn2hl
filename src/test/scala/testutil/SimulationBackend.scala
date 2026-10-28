package testutil

import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorCFlags, VerilatorFlags}
import firrtl.annotations.Annotation
import java.nio.file.Paths

/** Native Verilator is optional; the bundled Scala simulator is the default. */
object SimulationBackend {
  private lazy val contextHeader = Paths.get(getClass.getResource("/testutil/verilator-context.h").toURI).toString
  // ChiselTest 0.6.2 force-includes V<top>.h before Verilator's PCH. GCC
  // cannot load that PCH after parsing the first header, and the fallback
  // .fast/.slow text headers do not exist. Aggregate C++ builds avoid this
  // incompatible PCH path without changing RTL, tracing, or assertions.
  private val aggregateBuildFlags = Seq("--output-split", "0", "--output-split-cfuncs", "0", "--output-split-ctrace", "0")

  private val verilatorJobs = sys.props.get("verilatorJobs").map(_.trim).filter(_.nonEmpty).map(_.toInt).getOrElse(2)
  require(verilatorJobs > 0)

  def select(annotations: Seq[Annotation],
             simulator: String = sys.props.getOrElse("simulator", "treadle")): Seq[Annotation] = {
    simulator match {
      case "verilator" =>
        val existingFlags = annotations.collectFirst { case VerilatorFlags(flags) => flags }.getOrElse(Seq.empty)
        val existingCFlags = annotations.collect { case VerilatorCFlags(flags) => flags }.flatten
        // Last option wins, including over suites that explicitly request splitting.
        // Initialize the runtime context before any caller-supplied C++ probes
        // or model constructors. --threads alone controls the generated model,
        // not Verilator 5's default host-sized context pool.
        annotations.filterNot {
          case VerilatorBackendAnnotation => true
          case _: VerilatorFlags => true
          case _: VerilatorCFlags => true
          case _ => false
        } ++ Seq(VerilatorBackendAnnotation,
          VerilatorCFlags(Seq("-include", s"\"$contextHeader\"") ++ existingCFlags),
          VerilatorFlags(existingFlags ++ aggregateBuildFlags ++ Seq("--threads", "1")))
      case "treadle" => annotations.filterNot {
        case VerilatorBackendAnnotation => true
        case _: VerilatorFlags => true
        case _ => false
      }
      case other => throw new IllegalArgumentException(s"Unknown simulator: $other")
    }
  }
}
