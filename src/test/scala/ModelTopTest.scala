import chisel3._
import chiseltest._
import chiseltest.internal.CachingAnnotation
import model._
import testHelper.TestUtils._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import chiseltest.simulator.VerilatorBackendAnnotation

import java.nio.file.{Files, Path, Paths}
import scala.io.Source

class ModelTopTest
  extends AnyFlatSpec
    with ChiselScalatestTester
    with Matchers {

  behavior of "ModelTop"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)

  // ==========================================================================
  // HEX loader
  // ==========================================================================

  private def loadHex(path: Path, bits: Int, signed: Boolean): Vector[BigInt] = {
    require(Files.exists(path), s"HEX file not found: $path")
    require(bits > 0, s"Invalid bit width: $bits")

    val modulus = BigInt(1) << bits
    val source = Source.fromFile(path.toFile, "UTF-8")

    try {
      source.getLines().map(_.trim).filter(_.nonEmpty)
        .filterNot(_.startsWith("#")).map { line =>
          val cleaned = line.stripPrefix("0x").stripPrefix("0X")
          val raw = BigInt(cleaned, 16)

          require(raw >= 0 && raw < modulus, s"Value '$line' in $path does not fit in $bits bits")

          if (signed && raw.testBit(bits - 1))
            raw - modulus
          else
            raw
        }.toVector
    } finally {
      source.close()
    }
  }

  // ==========================================================================
  // Test
  // ==========================================================================

  it should "match the ONNX reference vectors" in {
    require(repetitions > 0, s"Expected a positive reference vector count, found $repetitions")

    // ------------------------------------------------------------------------
    // Load model metadata
    // ------------------------------------------------------------------------

    val model = ModelLoader.load(modelName)

    require(model.inputs.length == 1, "ModelTopTest currently expects one model input")
    require(model.outputs.length == 1, "ModelTopTest currently expects one model output")

    val inputShape = model.inputs.head.shape

    require(inputShape.nonEmpty && inputShape.head == 1, s"Expected batch size 1, found ${inputShape.mkString("[", ", ", "]")}")

    val inputElements = inputShape.tail.product
    val outputElements = model.outputs.head.shape.tail.product

    // ------------------------------------------------------------------------
    // Determine quantized input/output representation
    // ------------------------------------------------------------------------

    val modelInputName = model.inputs.head.name

    val inputNode = model.nodes.find(_.inputTensor == modelInputName).getOrElse(
      throw new IllegalArgumentException(s"No node consumes model input '$modelInputName'")
    )

    val (inputBits, inputSigned) =
      inputNode match {
        case node: ConvNode => (node.input.bits, node.input.signed)
        case node: LinearNode => (node.input.bits, node.input.signed)
        case other => throw new IllegalArgumentException(s"Cannot determine quantized input representation from ${other.nodeType}")
      }

    // ------------------------------------------------------------------------
    // Determine quantized output representation
    // ------------------------------------------------------------------------

    val modelOutputName = model.outputs.head.tensor.getOrElse(model.outputs.head.name)

    val outputNode = model.nodes.find(_.outputTensor == modelOutputName).getOrElse(
      throw new IllegalArgumentException(s"No node produces model output '$modelOutputName'")
    )

    val (outputBits, outputSigned) =
      outputNode match {
        case node: RequantizeNode => (node.output.bits, node.output.signed)
        case other => throw new IllegalArgumentException(s"Cannot determine quantized output representation from ${other.nodeType}")
      }

    // ------------------------------------------------------------------------
    // Reference vector directory
    // ------------------------------------------------------------------------

    val vectorDirectory = Paths.get("verification", "vectors", modelName)

    require(Files.exists(vectorDirectory),
      s"Reference vector directory not found: $vectorDirectory\n" +
      s"Generate the vectors before running this test."
    )

    // ------------------------------------------------------------------------
    // Load and validate reference vectors before compiling the simulator
    // ------------------------------------------------------------------------

    val vectors = Vector.tabulate(repetitions) { testIndex =>
      val indexString = f"$testIndex%03d"
      val inputPath = vectorDirectory.resolve(s"input_$indexString.hex")
      val outputPath = vectorDirectory.resolve(s"output_$indexString.hex")

      withClue(s"Model $modelName, $inputPath -> $outputPath: ") {
        val input = loadHex(inputPath, bits = inputBits, signed = inputSigned)
        val expected = loadHex(outputPath, bits = outputBits, signed = outputSigned)

        input.length shouldBe inputElements
        expected.length shouldBe outputElements

        (inputPath, outputPath, input, expected)
      }
    }

    // ------------------------------------------------------------------------
    // Chisel simulation
    // ------------------------------------------------------------------------

    // Reuse the native simulator when the circuit and annotations match.
    // Clear test_run_dir/ModelTop_should_match_the_ONNX_reference_vectors after
    // Chiseltest/native-compiler upgrades or partial removal of cached artifacts.
    test(new ModelTop(modelName)).withAnnotations(Seq(VerilatorBackendAnnotation, CachingAnnotation)) { dut =>
      for ((inputPath, outputPath, input, expected) <- vectors) {
        // ====================================================================
        // Drive Chisel input
        // ====================================================================

        val dutInput = getElements(dut.io.in)
        dutInput.length shouldBe input.length
        dutInput.zip(input).foreach { case (port, value) => port.poke(value.S) }

        // ====================================================================
        // Compare Chisel output with ONNX reference
        // ====================================================================

        val dutOutput = getElements(dut.io.out)

        dutOutput.length shouldBe expected.length
        dutOutput.zip(expected).zipWithIndex.foreach {
          case ((port, value), index) => port.expect(value.S, s"Model $modelName, $inputPath -> $outputPath output[$index]")
        }
        checkpoint()
      }
    }

    info(s"Checked ${vectors.size} reference vectors for $modelName")
  }
}
