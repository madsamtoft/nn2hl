package testHelper

import scala.io.Source
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters._
import scala.util.Using

object ReferenceUtils {

  def referenceVectorPaths(directory: Path): Vector[(Path, Path)] = {
    val inputs = Using.resource(Files.list(directory)) { paths =>
      paths.iterator().asScala
        .filter { path =>
          val name = path.getFileName.toString
          Files.isRegularFile(path) && name.startsWith("input_") && name.endsWith(".hex")
        }
        .toVector.sortBy(_.getFileName.toString)
    }

    require(inputs.nonEmpty, s"No reference input vectors found in $directory")

    inputs.map { inputPath =>
      val suffix = inputPath.getFileName.toString.stripPrefix("input_")
      inputPath -> directory.resolve(s"output_$suffix")
    }
  }

  def readSignedHex(path: Path, width: Int): Seq[BigInt] = {
    val modulus = BigInt(1) << width
    val signBit = BigInt(1) << (width - 1)

    val source = Source.fromFile(path.toFile)

    try {
      source
        .getLines()
        .filter(_.nonEmpty)
        .map { line =>
          val unsigned = BigInt(line.trim, 16)

          if ((unsigned & signBit) != 0)
            unsigned - modulus
          else
            unsigned
        }
        .toVector
    } finally {
      source.close()
    }
  }
}
