import chisel3._
import chiseltest._
import model._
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

  private val modelName =
    sys.props.getOrElse(
      "model",
      "simple_mnist_int8"
    )

  private val repetitions =
    sys.props
      .get("tests")
      .map(_.toInt)
      .getOrElse(3)

  // ==========================================================================
  // HEX loader
  // ==========================================================================

  private def loadHex(
                       path: Path,
                       bits: Int,
                       signed: Boolean
                     ): Vector[BigInt] = {

    require(Files.exists(path), s"HEX file not found: $path")
    require(bits > 0, s"Invalid bit width: $bits")

    val source = Source.fromFile(path.toFile, "UTF-8")

    try {
      source
        .getLines()
        .map(_.trim)
        .filter(_.nonEmpty)
        .filterNot(_.startsWith("#"))
        .map { line =>

          val cleaned =
            line
              .stripPrefix("0x")
              .stripPrefix("0X")

          val raw =
            BigInt(cleaned, 16)

          val modulus =
            BigInt(1) << bits

          require(
            raw >= 0 && raw < modulus,
            s"Value '$line' in $path does not fit in $bits bits"
          )

          if (signed && raw.testBit(bits - 1))
            raw - modulus
          else
            raw
        }
        .toVector

    } finally {
      source.close()
    }
  }

  // ==========================================================================
  // Test
  // ==========================================================================

  it should "match the ONNX reference vectors" in {

    // ------------------------------------------------------------------------
    // Load model metadata
    // ------------------------------------------------------------------------

    val model =
      ModelLoader.load(modelName)

    require(
      model.inputs.length == 1,
      "ModelTopTest currently expects one model input"
    )

    require(
      model.outputs.length == 1,
      "ModelTopTest currently expects one model output"
    )

    val inputShape =
      model.inputs.head.shape

    require(
      inputShape.length == 4,
      s"Expected NCHW input shape, found ${inputShape.mkString("[", ", ", "]")}"
    )

    val batch =
      inputShape(0)

    val channels =
      inputShape(1)

    val height =
      inputShape(2)

    val width =
      inputShape(3)

    require(
      batch == 1,
      "ModelTopTest currently only supports batch size 1"
    )

    val inputElements =
      channels * height * width

    val outputElements =
      model.outputs.head.shape.product

    // ------------------------------------------------------------------------
    // Determine quantized input/output representation
    // ------------------------------------------------------------------------

    val firstNode =
      model.nodes.head

    val inputBits =
      firstNode match {
        case node: ConvNode =>
          node.input.bits

        case node: LinearNode =>
          node.input.bits

        case other =>
          throw new IllegalArgumentException(
            s"Cannot determine input bit width from ${other.nodeType}"
          )
      }

    val inputSigned =
      firstNode match {
        case node: ConvNode =>
          node.input.signed

        case node: LinearNode =>
          node.input.signed

        case other =>
          throw new IllegalArgumentException(
            s"Cannot determine input signedness from ${other.nodeType}"
          )
      }

    val lastNode =
      model.nodes.last

    val outputBits =
      lastNode match {
        case node: ConvNode =>
          node.output.bits

        case node: LinearNode =>
          node.output.bits

        case other =>
          throw new IllegalArgumentException(
            s"Cannot determine output bit width from ${other.nodeType}"
          )
      }

    val outputSigned =
      lastNode match {
        case node: ConvNode =>
          node.output.signed

        case node: LinearNode =>
          node.output.signed

        case other =>
          throw new IllegalArgumentException(
            s"Cannot determine output signedness from ${other.nodeType}"
          )
      }

    // ------------------------------------------------------------------------
    // Reference vector directory
    // ------------------------------------------------------------------------

    val vectorDirectory =
      Paths.get(
        "verification",
        "vectors",
        modelName
      )

    require(
      Files.exists(vectorDirectory),
      s"Reference vector directory not found: $vectorDirectory\n" +
        s"Generate the vectors before running this test."
    )

    // ------------------------------------------------------------------------
    // Chisel simulation
    // ------------------------------------------------------------------------

    test(
      new ModelTop(modelName)
    ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>

      for (testIndex <- 0 until repetitions) {

        val indexString =
          f"$testIndex%03d"

        val inputPath =
          vectorDirectory.resolve(
            s"input_$indexString.hex"
          )

        val outputPath =
          vectorDirectory.resolve(
            s"output_$indexString.hex"
          )

        // ====================================================================
        // Load reference vectors
        // ====================================================================

        val input =
          loadHex(
            inputPath,
            bits = inputBits,
            signed = inputSigned
          )

        val expected =
          loadHex(
            outputPath,
            bits = outputBits,
            signed = outputSigned
          )

        // ====================================================================
        // Validate vector sizes
        // ====================================================================

        input.length shouldBe inputElements
        expected.length shouldBe outputElements

        // ====================================================================
        // Drive Chisel input
        // ====================================================================

        for {
          c <- 0 until channels
          h <- 0 until height
          w <- 0 until width
        } {
          val index =
            c * height * width +
              h * width +
              w

          dut.io.in(c)(h)(w).poke(
            input(index).S
          )
        }

        // ====================================================================
        // Compare Chisel output with ONNX reference
        // ====================================================================

        println(
          s"\n========= TEST $testIndex ========="
        )

        for (i <- expected.indices) {

          val hardware =
            dut.io.out(i)
              .peek()
              .litValue

          println(
            f"[$i%2d] ONNX = ${expected(i)}%4d | HW = $hardware%4d"
          )

          dut.io.out(i).expect(
            expected(i).S
          )
        }
      }
    }
  }
}