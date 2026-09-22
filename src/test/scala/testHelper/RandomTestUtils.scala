package testHelper

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Random

object RandomTestUtils {

  private val random = new Random(42)

  def randomInt(min: Int, max: Int): Int =
    random.nextInt(max - min + 1) + min

  def randomSigned(bitWidth: Int): BigInt =
    BigInt(bitWidth, random) - (BigInt(1) << (bitWidth - 1))

  def randomDouble(min: Double, max: Double): Double =
    min + random.nextDouble() * (max - min)

  def randomVector(length: Int, bitWidth: Int): Seq[BigInt] =
    Seq.fill(length)(randomSigned(bitWidth))

  def randomMatrix(rows: Int, cols: Int, bitWidth: Int): Seq[Seq[BigInt]] =
    Seq.fill(rows, cols)(randomSigned(bitWidth))

  def toHex(value: BigInt, bits: Int): String = {
    val mask = (BigInt(1) << bits) - 1
    val encoded = value & mask
    val digits = (bits + 3) / 4
    encoded.toString(16).reverse.padTo(digits, '0').reverse
  }

  def writeHex(values: Seq[BigInt], bits: Int): Path = {
    val dir = Path.of("build", "test-memory")
    Files.createDirectories(dir)
    val path = Files.createTempFile(dir, "linear_", ".hex")
    val lines = values.map(value => toHex(value, bits))
    Files.write(path, lines.mkString("\n").getBytes(StandardCharsets.UTF_8))
    path
  }

}