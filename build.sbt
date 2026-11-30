scalaVersion := "2.13.14"

Test / fork := true
// Shared simulator paths and seeded test helpers require serial suites.
Test / parallelExecution := false
// ChiselTest 0.6.2 invokes make -j Runtime.availableProcessors, ignoring
// Verilator's --build-jobs. Limit the forked test JVM so that actual make uses
// the requested job count. This does not change hardware PARALLELISM.
Test / javaOptions ++= {
  if (sys.props.get("simulator").contains("verilator")) {
    val jobs = sys.props.get("verilatorJobs").map(_.toInt).getOrElse(1)
    require(jobs > 0, "verilatorJobs must be positive")
    Seq(s"-XX:ActiveProcessorCount=$jobs")
  } else Seq.empty
}
// Command-line make variables supplied through MAKEFLAGS override the generated
// classes.mk, including designs too small to trigger Verilator's split heuristic.
Test / envVars ++= {
  if (sys.props.get("simulator").contains("verilator")) {
    val separate = Map("MAKEFLAGS" -> (sys.env.getOrElse("MAKEFLAGS", "") + " VM_PARALLEL_BUILDS=1").trim)
    // Verilator opts ccache into PCH reuse with pch_defines,time_macros. Clang's
    // cached PCH can reference a deleted suite's absolute header path. Restore
    // strict cache checks for CI's disposable builds; non-PCH objects still cache.
    if (sys.props.contains("nn2hl.ciResults")) separate + ("CCACHE_SLOPPINESS" -> "")
    else separate
  } else Map.empty[String, String]
}
Test / javaOptions ++= Seq(
  "-Xmx4G"
) ++ Seq(
  sys.props.get("nn2hl.ciResults").map(v => s"-Dnn2hl.ciResults=$v"),
  sys.props.get("nn2hl.ciPython").map(v => s"-Dnn2hl.ciPython=$v"),
  sys.props.get("nn2hl.ciRetainFailedArtifacts").map(v => s"-Dnn2hl.ciRetainFailedArtifacts=$v"),
  sys.props.get("model").map(value => s"-Dmodel=$value"),
  sys.props.get("tests").map(value => s"-Dtests=$value"),
  sys.props.get("parallelism").map(v => s"-Dparallelism=$v"),
  sys.props.get("simulator").map(v => s"-Dsimulator=$v"),
  sys.props.get("verilatorJobs").map(v => s"-DverilatorJobs=$v"),
  sys.props.get("verilatorOutputSplit").map(v => s"-DverilatorOutputSplit=$v"),
  sys.props.get("referenceSource").map(v => s"-DreferenceSource=$v"),
  sys.props.get("nn2hl.legacyReferences").map(v => s"-Dnn2hl.legacyReferences=$v"),
  sys.props.get("nn2hl.referencePython").map(v => s"-Dnn2hl.referencePython=$v"),
  sys.props.get("requantizeFractionalBits").map(v => s"-DrequantizeFractionalBits=$v"),
  sys.props.get("softmaxFractionalBits").map(v => s"-DsoftmaxFractionalBits=$v"),
  sys.props.get("nn2hl.verify").map(v => s"-Dnn2hl.verify=$v"),
  sys.props.get("nn2hl.profile").map(v => s"-Dnn2hl.profile=$v"),
  sys.props.get("nn2hl.chainOperators").map(v => s"-Dnn2hl.chainOperators=$v"),
  sys.props.get("nn2hl.eliminateViews").map(v => s"-Dnn2hl.eliminateViews=$v"),
  sys.props.get("nn2hl.profile").map(v => s"-Dnn2hl.profile=$v"),
  sys.props.get("nn2hl.pipelining").map(v => s"-Dnn2hl.pipelining=$v"),
  sys.props.get("nn2hl.dualPortActivation").map(v => s"-Dnn2hl.dualPortActivation=$v")
).flatten

Compile / run / fork := true
Compile / run / javaOptions ++= Seq(
  "-Xmx4G"
) ++ Seq(
  sys.props.get("requantizeFractionalBits").map(v => s"-DrequantizeFractionalBits=$v"),
  sys.props.get("softmaxFractionalBits").map(v => s"-DsoftmaxFractionalBits=$v"),
  sys.props.get("nn2hl.verify").map(v => s"-Dnn2hl.verify=$v"),
  sys.props.get("nn2hl.profile").map(v => s"-Dnn2hl.profile=$v"),
  sys.props.get("nn2hl.chainOperators").map(v => s"-Dnn2hl.chainOperators=$v"),
  sys.props.get("nn2hl.eliminateViews").map(v => s"-Dnn2hl.eliminateViews=$v"),
  sys.props.get("nn2hl.profile").map(v => s"-Dnn2hl.profile=$v"),
  sys.props.get("nn2hl.pipelining").map(v => s"-Dnn2hl.pipelining=$v"),
  sys.props.get("nn2hl.dualPortActivation").map(v => s"-Dnn2hl.dualPortActivation=$v")
).flatten

scalacOptions ++= Seq(
  "-feature",
  "-language:reflectiveCalls"
)

val chiselVersion = "3.6.1"

addCompilerPlugin(
  "edu.berkeley.cs" % "chisel3-plugin" % chiselVersion cross CrossVersion.full
)

libraryDependencies += "org.json4s" %% "json4s-native" % "3.6.12"
libraryDependencies += "edu.berkeley.cs" %% "chisel3" % chiselVersion
libraryDependencies += "edu.berkeley.cs" %% "chiseltest" % "0.6.2" % Test

name := "nn2hl"

// CI checks the compiled discovery result against its reviewed suite inventory.
lazy val ciDiscover = taskKey[Unit]("Write compiled test suite names for CI coverage checks")
ciDiscover := {
  val names = (Test / definedTests).value.map(_.name).sorted
  require(names.nonEmpty, "No Scala test suites discovered")
  IO.writeLines(target.value / "ci-suites.txt", names)
}

// The runner queues this before any testOnly in the same sbt session, so a
// missing/unclassified/duplicate suite fails before simulation, without a
// second sbt startup or compiling in a separate process.
lazy val ciCheckDiscovery = taskKey[Unit]("Check compiled suites against the reviewed CI inventory")
ciCheckDiscovery := {
  ciDiscover.value
  val command = Seq(sys.props("nn2hl.ciPython"), "-B", "-m", "ci.run_scala", "check-discovery")
  require(scala.sys.process.Process(command, baseDirectory.value).! == 0,
    "CI compiled suite inventory check failed")
}

// ci.run_scala queues testOnly / completion pairs in one sbt session. A failed
// test aborts the command queue, retaining that suite's native build for diagnosis.
lazy val ciCompleteSuite = inputKey[Unit]("Archive a successful CI suite and retire its simulator outputs")
ciCompleteSuite := {
  val suites = complete.DefaultParsers.spaceDelimited("suite").parsed
  require(suites.size == 1, "ciCompleteSuite requires exactly one suite")
  val command = Seq(sys.props("nn2hl.ciPython"), "-B", "-m", "ci.simulation_artifacts", "complete",
    suites.head, sys.props("nn2hl.ciResults")) ++
    sys.props.get("nn2hl.ciModelNodes").toSeq.flatMap(value => Seq("--model-nodes", value))
  require(scala.sys.process.Process(command, baseDirectory.value).! == 0,
    "CI suite report/storage completion failed")
}

addCommandAlias(
  "coverageTest",
  ";clean;coverage;test;coverageReport;coverageOff"
)
