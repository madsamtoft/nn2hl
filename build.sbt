scalaVersion := "2.13.14"

Test / fork := true
Test / javaOptions += "-Xmx4G"

scalacOptions ++= Seq(
  "-feature",
  "-language:reflectiveCalls",
)

val chiselVersion = "3.6.1"

addCompilerPlugin(
  "edu.berkeley.cs" % "chisel3-plugin" % chiselVersion cross CrossVersion.full
)

libraryDependencies += "edu.berkeley.cs" %% "chisel3" % chiselVersion
libraryDependencies += "edu.berkeley.cs" %% "chiseltest" % "0.6.2" % Test

// Library name
name := "nn2hl"

// Run tests with coverage and generate the HTML report
addCommandAlias(
  "coverageTest",
  ";clean;coverage;test;coverageReport;coverageOff"
)
