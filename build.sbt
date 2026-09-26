scalaVersion := "2.13.14"

Test / fork := true
Test / javaOptions ++= Seq(
  "-Xmx4G"
) ++ Seq(
  sys.props.get("model").map(value => s"-Dmodel=$value"),
  sys.props.get("tests").map(value => s"-Dtests=$value"),
  sys.props.get("parallelism").map(v => s"-Dparallelism=$v"),
  sys.props.get("requantize_fractional_bits").map(v => s"-DrequantizeFractionalBits=$v"),
  sys.props.get("softmax_fractional_bits").map(v => s"-DsoftmaxFractionalBits=$v")
).flatten

Compile / run / fork := true
Compile / run / javaOptions += "-Xmx4G"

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

addCommandAlias(
  "coverageTest",
  ";clean;coverage;test;coverageReport;coverageOff"
)