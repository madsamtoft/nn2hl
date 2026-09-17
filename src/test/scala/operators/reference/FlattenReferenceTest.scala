package operators.reference

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import operators._
import testHelper.ReferenceUtils._
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.Paths

class FlattenReferenceTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Flatten ONNX reference"

  private val modelName = "simple_mnist_int8"
  private val channels = 8
  private val height = 26
  private val width = 26
  private val vectorDirectory = Paths.get("verification", "vectors", modelName, "001_flatten")

  it should "match all ONNX reference vectors" in {
    val vectors = referenceVectorPaths(vectorDirectory)
    val elementCount = channels * height * width
    test(new Flatten(channels, height, width)).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
      for ((inputPath, outputPath) <- vectors) {
        withClue(s"$inputPath -> $outputPath: ") {
          val input = readSignedHex(inputPath, 8)
          val expected = readSignedHex(outputPath, 8)
          assert(input.size == elementCount, s"Expected $elementCount inputs, got ${input.size}")
          assert(expected.size == elementCount, s"Expected $elementCount outputs, got ${expected.size}")
          var index = 0

          for { c <- 0 until channels; h <- 0 until height; w <- 0 until width } {
            dut.io.in(c)(h)(w).poke(input(index).S)
            index += 1
          }

          for (i <- expected.indices) {
            dut.io.out(i).expect(expected(i).S, s"$inputPath -> $outputPath output[$i]")
          }
          checkpoint()
        }
      }
    }

    info(s"Checked ${vectors.size} reference vectors")
  }
}
