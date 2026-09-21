package testHelper

import java.nio.file.{Files, Path}
import scala.io.Source
import scala.jdk.CollectionConverters._
import scala.util.Using

object ReferenceUtils {

  def referenceVectorPaths(directory: Path): Vector[(Path, Path)] = {
    val inputs = Using.resource(Files.list(directory)) { paths =>
      paths.iterator().asScala
        .filter { path =>
          val name = path.getFileName.toString
          Files.isRegularFile(path) && name.startsWith("input_") && name.endsWith(".hex")
        }.toVector.sortBy(_.getFileName.toString)
    }

    require(inputs.nonEmpty, s"No reference input vectors found in $directory")

    inputs.map { inputPath =>
      val suffix = inputPath.getFileName.toString.stripPrefix("input_")
      val outputPath = directory.resolve(s"output_$suffix")

      require(Files.exists(outputPath), s"Reference output vector not found: $outputPath")

      inputPath -> outputPath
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

  def readSignedHex(path: Path, bits: Int): Vector[BigInt] =
    readHex(path, bits, signed = true)
}