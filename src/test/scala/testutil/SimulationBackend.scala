package testutil

import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorCFlags, VerilatorFlags}
import firrtl.annotations.Annotation
import java.nio.file.Paths

/** Native Verilator is optional; the bundled Scala simulator is the default. */
object SimulationBackend {
  private lazy val contextHeader = Paths.get(getClass.getResource("/testutil/verilator-context.h").toURI).toString
  private val outputSplit = sys.props.get("verilatorOutputSplit").map(_.toInt).getOrElse(5000)
  require(outputSplit >= 0, "verilatorOutputSplit must be nonnegative (0 disables source/function splitting)")

  def select(annotations: Seq[Annotation],
             simulator: String = sys.props.getOrElse("simulator", "treadle")): Seq[Annotation] = {
    simulator match {
      case "verilator" =>
        val existingFlags = annotations.collectFirst { case VerilatorFlags(flags) => flags }.getOrElse(Seq.empty)
        val existingCFlags = annotations.collect { case VerilatorCFlags(flags) => flags }.flatten
        // Keep one source/function split threshold for every suite. Last option wins.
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
          VerilatorFlags(existingFlags ++ Seq("--output-split", outputSplit.toString,
            "--output-split-cfuncs", outputSplit.toString, "--threads", "1")))
      case "treadle" => annotations.filterNot {
        case VerilatorBackendAnnotation => true
        case _: VerilatorFlags => true
        case _ => false
      }
      case other => throw new IllegalArgumentException(s"Unknown simulator: $other")
    }
  }
}
