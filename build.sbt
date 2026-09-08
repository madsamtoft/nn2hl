scalaVersion := "2.13.10"

Test / fork := true
Test / javaOptions += "-Xmx4G"

scalacOptions ++= Seq(
  "-feature",
  "-language:reflectiveCalls",
)

// Chisel 3.5
addCompilerPlugin("edu.berkeley.cs" % "chisel3-plugin" % "3.5.6" cross CrossVersion.full)
libraryDependencies += "edu.berkeley.cs" %% "chisel3" % "3.5.6"
libraryDependencies += "edu.berkeley.cs" %% "chiseltest" % "0.5.6"
libraryDependencies += "org.json4s" %% "json4s-native" % "3.6.12"
libraryDependencies += "edu.berkeley.cs" % "ip-contributions" % "0.5.4"

libraryDependencies += "net.fornwall" % "jelf" % "0.9.0"
libraryDependencies += "com.fazecast" % "jSerialComm" % "[2.0.0,3.0.0)"

// Allow the selected scala-xml version despite the older ScalaTest dependency.
libraryDependencySchemes += "org.scala-lang.modules" %% "scala-xml" % VersionScheme.Always

// Library name
name := "nn2hl"

// Run tests with coverage and generate the HTML report
addCommandAlias("coverageTest", ";clean;jacoco")
