package top

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import model._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import testutil.ReferenceUtils._
import testutil.TestUtils._

import java.nio.file.{Files, Paths}

class ModelTopTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "ModelTop"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)

  it should "match the reference vectors through ping-pong execution" in {
    require(repetitions > 0, s"Expected a positive reference vector count, found $repetitions")
    require(parallelism == 1, "ModelTopTest measures the implemented P=1 execution; P>1 values are projections only")

    val model = ModelLoader.load(modelName)

    require(model.inputs.length == 1, "top.ModelTopTest currently expects one model input")
    require(model.outputs.length == 1, "top.ModelTopTest currently expects one model output")

    val inputShape = model.inputs.head.shape
    val outputShape = model.outputs.head.shape

    require(inputShape.nonEmpty && inputShape.head == 1, s"Expected input batch size 1, found ${inputShape.mkString("[", ", ", "]")}")
    require(outputShape.nonEmpty && outputShape.head == 1, s"Expected output batch size 1, found ${outputShape.mkString("[", ", ", "]")}")

    val inputElements = inputShape.tail.product
    val outputElements = outputShape.tail.product

    val inputRepresentation = inputFormat(model)
    val outputRepresentation = outputFormat(model)

    val vectorDirectory = testutil.TestUtils.vectorDirectory(modelName)
    info(s"Model reference source: $referenceSource; vectors: $vectorDirectory")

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

    test(new ModelTop(modelName, parallelism)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>

      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      for (((inputPath, outputPath, input, expected), vectorIndex) <- vectors.zipWithIndex) {
        val maxCycles = timeoutModelCycles(model, parallelism)
        val clue = s"Model $modelName, $inputPath -> $outputPath"

        val inputCycles = sendTensor(dut.clock, dut.io.in, input)
        val outputCycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, clue)
        // The initial clock establishes the idle handshake state for the first transaction.
        val setupCycles = if (vectorIndex == 0) 1L else 0L
        val cycles = setupCycles + inputCycles + outputCycles

        info(s"Model output (${tensorTransferCount(expected.length, parallelism)} transfers)\n${formatCycleCount(cycles, parallelism)}")

        dut.io.out.valid.expect(false.B)
        dut.io.in.ready.expect(true.B)
      }
    }
    info(s"Checked ${vectors.size} reference vectors for $modelName")
  }
}
