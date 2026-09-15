package testHelper

import scala.io.Source
import java.nio.file.Path

object ReferenceUtils {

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
        .toSeq
    } finally {
      source.close()
    }
  }
}