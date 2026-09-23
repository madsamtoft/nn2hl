import chisel3._
import chiseltest._
import chiseltest.internal.CachingAnnotation
import chiseltest.simulator.VerilatorBackendAnnotation

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Paths}

import model._
import testHelper.ReferenceUtils._
import testHelper.TestUtils._

class ModelTopTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "ModelTop"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)

  it should "match the ONNX reference vectors" in {
    require(repetitions > 0, s"Expected a positive reference vector count, found $repetitions")

    val model = ModelLoader.load(modelName)

    require(model.inputs.length == 1, "ModelTopTest currently expects one model input")
    require(model.outputs.length == 1, "ModelTopTest currently expects one model output")

    val inputShape = model.inputs.head.shape
    val outputShape = model.outputs.head.shape

    require(inputShape.nonEmpty && inputShape.head == 1, s"Expected input batch size 1, found ${inputShape.mkString("[", ", ", "]")}")
    require(outputShape.nonEmpty && outputShape.head == 1, s"Expected output batch size 1, found ${outputShape.mkString("[", ", ", "]")}")

    val inputElements = inputShape.tail.product
    val outputElements = outputShape.tail.product

    val inputRepresentation = inputFormat(model)
    val outputRepresentation = outputFormat(model)

    val vectorDirectory = Paths.get("verification", "vectors", modelName)

    require(Files.exists(vectorDirectory), s"Reference vector directory not found: $vectorDirectory\n" + "Generate the vectors before running this test.")

    val vectors = Vector.tabulate(repetitions) { testIndex =>
      val indexString = f"$testIndex%03d"

      val inputPath = vectorDirectory.resolve(s"input_$indexString.hex")

      val outputPath = vectorDirectory.resolve(s"output_$indexString.hex")

      require(Files.exists(inputPath), s"Reference input not found: $inputPath")
      require(Files.exists(outputPath), s"Reference output not found: $outputPath")

      withClue(s"Model $modelName, $inputPath -> $outputPath: ") {
        val input = readHex( inputPath, inputRepresentation.bits, inputRepresentation.signed)
        val expected =readHex( outputPath, outputRepresentation.bits, outputRepresentation.signed)

        input.length shouldBe inputElements
        expected.length shouldBe outputElements

        (inputPath, outputPath, input, expected)
      }
    }

    test(new ModelTop(modelName, parallelism))
      .withAnnotations(Seq(VerilatorBackendAnnotation, CachingAnnotation)
      ) { dut =>

        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for ((inputPath, outputPath, input, expected) <- vectors) {
          val maxCycles = timeoutModelCycles(model, parallelism)
          val clue = s"Model $modelName, $inputPath -> $outputPath"

          sendTensor(dut.clock, dut.io.in, input)
          val cycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, clue, stallFirstBeatCycles = 2)

          info(s"Model produced ${tensorBeatCount(expected.length, parallelism)} output beats in $cycles cycles")

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }
    info(s"Checked ${vectors.size} reference vectors for $modelName")
  }
}
