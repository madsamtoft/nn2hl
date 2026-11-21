package testutil

import java.nio.file.{Files, LinkOption, Paths}
import org.scalatest.Outcome
import scala.sys.process.Process
import scala.util.control.NonFatal

/** CI-only retirement after the whole test, including ChiselTest teardown and
  * assertions inspecting generated files. Opt in only for suites using default
  * target directories and serial fixtures; never call from inside test(...).
  */
object CiSimulationArtifacts {
  def withFixture(name: String)(body: => Outcome): Outcome = {
    if (!sys.props.contains("nn2hl.ciResults")) return body
    val directory = Paths.get("test_run_dir", chiseltest.experimental.sanitizeFileName(name))
    require(!Files.isSymbolicLink(directory.getParent), "Refusing symlinked simulator root")
    require(!Files.exists(directory, LinkOption.NOFOLLOW_LINKS),
      s"Existing simulator output at $directory; move it aside before running CI")
    var outcome: Option[Outcome] = None
    var thrown: Option[Throwable] = None
    try {
      val result = body
      outcome = Some(result)
      result
    } catch {
      case NonFatal(error) => thrown = Some(error); throw error
    } finally {
      // Fatal VM errors/interruptions may leave an active simulator: retain all.
      val retainFailure = sys.props.get("nn2hl.ciRetainFailedArtifacts").contains("true") &&
        !outcome.exists(_.isSucceeded)
      if ((outcome.nonEmpty || thrown.nonEmpty) && !retainFailure) {
        try {
          val status = if (outcome.exists(_.isSucceeded)) "passed" else "failed"
          val command = Seq(sys.props("nn2hl.ciPython"), "-B", "-m", "ci.simulation_artifacts",
            "complete-test", directory.toString, sys.props("nn2hl.ciResults"), status)
          require(Process(command).! == 0, s"CI simulator retirement failed for $directory")
        } catch {
          case NonFatal(error) =>
            val original = thrown.orElse(outcome.flatMap(_.toOption))
            original match {
              case Some(failure) =>
                failure.addSuppressed(error)
                System.err.println(s"CI simulator retirement failed: $error")
              case None => throw error
            }
        }
      }
    }
  }
}
