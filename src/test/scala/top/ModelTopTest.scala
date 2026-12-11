package top

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import model._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import testutil.ReferenceUtils._
import testutil.TestUtils._

import java.nio.file.Files

class ModelTopTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "ModelTop"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)
  // Repeat the same strict cohort without resetting the DUT. This exercises
  // stage restart without inventing or overwriting numerical reference data.
  private val consecutiveRuns = sys.env.get("NN2HL_MODEL_REPEATS").map(_.toInt).getOrElse(1)
  require(consecutiveRuns > 0)

  private lazy val referenceVectors = {
    require(repetitions > 0)
    require(parallelism > 0 && chisel3.util.isPow2(parallelism))

    validateReferences(modelName, repetitions)

    val model = ModelLoader.load(modelName)

    require(model.inputs.length == 1)
    require(model.outputs.length == 1)

    val inputShape  = model.inputs.head.shape
    val outputShape = model.outputs.head.shape

    require(inputShape.nonEmpty && inputShape.head == 1)
    require(outputShape.nonEmpty && outputShape.head == 1)

    val inputElements  = inputShape.tail.product
    val outputElements = outputShape.tail.product

    val inputRepresentation  = inputFormat(model)
    val outputRepresentation = outputFormat(model)

    val directory = testutil.TestUtils.vectorDirectory(modelName)

    require(Files.isDirectory(directory), s"Missing references: $directory")

    Vector.tabulate(repetitions) { index =>
      val name = f"$index%03d"

      val inputPath = directory.resolve(s"input_$name.hex")
      val outputPath = directory.resolve(s"output_$name.hex")

      require(Files.exists(inputPath))
      require(Files.exists(outputPath))

      val input    = readHex(inputPath,  inputRepresentation.bits,  inputRepresentation.signed)
      val expected = readHex(outputPath, outputRepresentation.bits, outputRepresentation.signed)

      input.size shouldBe inputElements
      expected.size shouldBe outputElements

      (input, expected)
    }
  }

  it should "match references and measure inference cycles" in {
    val vectors = referenceVectors
    val model = ModelLoader.load(modelName)
    val maxCycles = timeoutModelCycles(model, 1) * (if (parallelism == 1) 1L else 2L)

    test(new ModelTop(modelName, parallelism))
      .withAnnotations(testutil.SimulationBackend.select(Seq(
        VerilatorBackendAnnotation,
        WriteVcdAnnotation
      ))) { dut =>

        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        for (round <- 0 until consecutiveRuns; ((input, expected), index) <- vectors.zipWithIndex) {
          val clue = s"model=$modelName P=$parallelism round=$round vector=$index"

          val maxInputCycles = tensorTransferCount(input.size, parallelism) * 16L + 256L

          val inputCycles  = sendTensor(dut.clock,    dut.io.in,  input,    maxInputCycles, clue)
          val outputCycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles,      clue)

          dut.inferenceCycles.valid.expect(true.B)

          val executionCycles = dut.inferenceCycles.bits.peek().litValue
          val transactionCycles = inputCycles + outputCycles + (if (round == 0 && index == 0) 1L else 0L)

          info(s"Round $round vector $index: execution=$executionCycles cycles, " + s"transaction=$transactionCycles cycles")
        }

        info(s"Model=$modelName P=$parallelism verified_vectors=${vectors.size} completed_inferences=${vectors.size * consecutiveRuns}")
      }
  }
}
