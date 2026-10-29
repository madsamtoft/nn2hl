package testutil

import java.nio.file.{Files, Path, Paths}
import java.util.concurrent.TimeUnit
import scala.io.Source
import scala.util.Using

object ReferenceUtils {

  /** Use CI's shared preflight once per suite, never once per node or simulation clock. */
  def validateReferences(model: String, count: Int): String =
    validateReferences(model, count, TestUtils.vectorDirectory(model), Paths.get("artifacts"),
      TestUtils.referenceSource, sys.props.getOrElse("nn2hl.legacyReferences", "false").toBoolean)

  def validateReferences(model: String, count: Int, directory: Path, artifacts: Path,
                         source: String, allowLegacy: Boolean): String = {
    val precision = config.NumericalPrecision.fromSystemProperties
    val python = sys.props.getOrElse("nn2hl.referencePython",
      if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3")
    val command = Seq(python, "-B", "-m", "verification.reference.provenance",
      "--model", model, "--source", source, "--tests", count.toString,
      "--directory", directory.toString, "--artifacts", artifacts.toString,
      "--requantize-fractional-bits", precision.requantizeFractionalBits.toString,
      "--softmax-fractional-bits", precision.softmaxFractionalBits.toString) ++
      (if (allowLegacy) Seq("--allow-legacy") else Seq.empty)
    // A file avoids pipe-buffer deadlock for large reports; cleanup includes startup/timeout failures.
    val capture = Files.createTempFile("nn2hl-reference-preflight-", ".log")
    try {
      val process = try new ProcessBuilder(command: _*).redirectErrorStream(true)
        .redirectOutput(capture.toFile).start()
      catch { case error: java.io.IOException =>
        throw new IllegalArgumentException(s"Reference preflight model=$model source=$source: cannot run $python; " +
          "set -Dnn2hl.referencePython=/path/to/python3 (standard library only)", error)
      }
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        throw new IllegalArgumentException(s"Reference preflight timeout model=$model source=$source directory=$directory")
      }
      val report = Files.readString(capture).trim
      require(process.exitValue() == 0,
        s"Reference preflight model=$model source=$source directory=$directory exit=${process.exitValue()}: $report")
      val summary = try org.json4s.native.JsonMethods.parse(report)
      catch { case scala.util.control.NonFatal(error) =>
        throw new IllegalArgumentException(s"Reference preflight model=$model source=$source " +
          s"expected=JSON validation report observed=$report", error)
      }
      val status = summary \ "status"
      require((summary \ "model") == org.json4s.JString(model) &&
        (summary \ "reference_source") == org.json4s.JString(source) &&
        (status == org.json4s.JString("provenance-validated") ||
          (allowLegacy && status == org.json4s.JString("UNVERIFIED legacy compatibility"))),
        s"Reference preflight model=$model source=$source expected=matching validated status observed=$report")
      // Strict success is quiet; legacy use must still disclose missing guarantees.
      if (status != org.json4s.JString("provenance-validated")) println(s"Reference preflight: $report")
      report
    } finally Files.deleteIfExists(capture)
  }

  /** Exact indices, including canonical zero padding; never substitute another available pair. */
  def referenceVectorPaths(directory: Path, count: Int): Vector[(Path, Path)] = {
    require(count > 0, s"Reference vector count must be positive, found $count")
    Vector.tabulate(count) { index =>
      val inputPath = directory.resolve(f"input_$index%03d.hex")
      val outputPath = directory.resolve(f"output_$index%03d.hex")
      for (path <- Seq(inputPath, outputPath)) {
        require(Files.isRegularFile(path) && Files.size(path) > 0,
          s"Reference index=$index artifact=$path expected=nonempty file observed=missing/empty")
      }
      (inputPath, outputPath)
    }
  }

  def readHex(path: Path, bits: Int, signed: Boolean): Vector[BigInt] = {
    require(Files.exists(path), s"HEX file not found: $path")
    require(bits > 0, s"Invalid bit width: $bits")

    val modulus = BigInt(1) << bits
    val source = Source.fromFile(path.toFile, "UTF-8")

    try {
      source.getLines().map(_.trim).filter(_.nonEmpty).filterNot(_.startsWith("#")).map { line =>
        val cleaned = line.stripPrefix("0x").stripPrefix("0X")
        val raw = BigInt(cleaned, 16)
        require(raw >= 0 && raw < modulus, s"Value '$line' in $path does not fit in $bits bits")

        if (signed && raw.testBit(bits - 1))
          raw - modulus
        else
          raw
      }.toVector
    } finally {
      source.close()
    }
  }
}
