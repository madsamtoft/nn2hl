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
  if (sys.props.get("simulator").contains("verilator"))
    Map("MAKEFLAGS" -> (sys.env.getOrElse("MAKEFLAGS", "") + " VM_PARALLEL_BUILDS=1").trim)
  else Map.empty[String, String]
}
Test / javaOptions ++= Seq(
  "-Xmx4G"
) ++ Seq(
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
  sys.props.get("nn2hl.eliminateViews").map(v => s"-Dnn2hl.eliminateViews=$v")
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
  sys.props.get("nn2hl.eliminateViews").map(v => s"-Dnn2hl.eliminateViews=$v")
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

addCommandAlias(
  "coverageTest",
  ";clean;coverage;test;coverageReport;coverageOff"
)
