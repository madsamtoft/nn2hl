package operators.reference

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import operators._
import testHelper.ReferenceUtils._
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.{Files, Paths}
import scala.jdk.CollectionConverters._

class FlattenReferenceTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Flatten ONNX reference"

  private val modelName = "simple_mnist_int8"
  private val channels = 8
  private val height = 26
  private val width = 26
  private val vectorDirectory = Paths.get("verification", "vectors", modelName, "001_flatten")

  private val tests =
    Files.list(vectorDirectory).iterator().asScala
      .filter(_.getFileName.toString.startsWith("input_"))
      .toSeq.sortBy(_.getFileName.toString)

  for ((inputPath, testIndex) <- tests.zipWithIndex) {
    it should s"match ONNX reference - test $testIndex" in {
      val outputPath = vectorDirectory.resolve(f"output_$testIndex%03d.hex")
      test(new Flatten(channels, height, width)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>
        val input = readSignedHex(inputPath, 8)
        val expected = readSignedHex(outputPath, 8)
        var index = 0

        for { c <- 0 until channels; h <- 0 until height; w <- 0 until width } {
          dut.io.in(c)(h)(w).poke(input(index).S)
          index += 1
        }

        for (i <- expected.indices) {
          dut.io.out(i).expect(expected(i).S)
        }
      }
    }
  }
}