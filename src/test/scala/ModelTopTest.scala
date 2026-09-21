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
  private val operatorMacs = sys.props.get("operatorMacs").map(_.toInt).getOrElse(1)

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

    test(new ModelTop(modelName, operatorMacs))
      .withAnnotations(Seq(VerilatorBackendAnnotation, CachingAnnotation)
      ) { dut =>

        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for ((inputPath, outputPath, input, expected) <- vectors) {
          pokeElements(dut.io.in.bits, input)

          dut.io.in.ready.expect(true.B)
          dut.io.in.valid.poke(true.B)
          dut.clock.step()
          dut.io.in.valid.poke(false.B)

          var cycles = 1L
          val maxCycles = timeoutModelCycles(model, operatorMacs)

          while (!dut.io.out.valid.peek().litToBoolean && cycles < maxCycles) {
            dut.clock.step()
            cycles += 1
          }

          withClue(s"Model did not produce output within $maxCycles cycles") {
            dut.io.out.valid.peek().litToBoolean shouldBe true
          }

          expectElements(dut.io.out.bits, expected, s"Model $modelName, $inputPath -> $outputPath")

          // Consume Result
          dut.io.out.valid.expect(true.B)

          dut.io.out.ready.poke(true.B)
          dut.clock.step()

          dut.io.out.ready.poke(false.B)

          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }
      }
    info(s"Checked ${vectors.size} reference vectors for $modelName")
  }
}