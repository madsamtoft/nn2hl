package testHelper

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

}
