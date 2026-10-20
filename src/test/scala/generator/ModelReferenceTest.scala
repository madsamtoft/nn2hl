package generator

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import model.ModelLoader
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import testutil.ReferenceUtils._
import testutil.TestUtils._

class ModelReferenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)

  require(repetitions > 0, s"Expected a positive reference vector count, got $repetitions")
  require(parallelism > 0 && chisel3.util.isPow2(parallelism), "Node execution requires power-of-two parallelism")

  println(s"Testing model: $modelName")
  println(s"Selected model reference source: $referenceSource; node references: integer")
  private val provenance = validateReferences(modelName, repetitions)
  private val model = ModelLoader.load(modelName)

  model.nodes.foreach { node =>
    it should s"match the reference for ${node.name}" in {
      val inputInfo = nodeInputInfo(model, node)
      val outputInfo = nodeOutputInfo(model, node)
      val vectorDirectory = nodeVectorDirectory(modelName, node)
      // Decode and check lengths before elaboration, not after starting a simulator.
      val vectors = referenceVectorPaths(vectorDirectory, repetitions).map { case (inputPath, outputPath) =>
        val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
        val expected = readHex(outputPath, outputInfo.bits, outputInfo.signed)
        input.length shouldBe inputInfo.shape.product
        expected.length shouldBe outputInfo.shape.product
        (inputPath, outputPath, input, expected)
      }

      println(s"Compiling node: ${node.name}")

      try {
        test(new NodeTop(model, node, inputInfo.shape, inputInfo.bits, outputInfo.shape,
          outputInfo.bits, parallelism)).withAnnotations(testutil.SimulationBackend.select(Seq(
          WriteVcdAnnotation,
          VerilatorBackendAnnotation,
          VerilatorFlags(Seq("--output-split", "20000", "--output-split-cfuncs", "20000")
          )))) { dut =>
          dut.clock.setTimeout(0)

          // Initial handshake state
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.clock.step()

          for (((inputPath, outputPath, input, expected), vectorIndex) <- vectors.zipWithIndex) {

            val maxCycles = if (parallelism == 1) timeoutCycles(model, node, 1)
              else timeoutCycles(model, node, 1) * 2L +
                (inputInfo.shape.product.toLong + outputInfo.shape.product.toLong) * 16L + 256L

            val executionCycles = if (isStreamingNode(node) && parallelism == 1) {
              transferTensor(dut.clock, dut.io.in, dut.io.out, input, expected, s"${node.name}: $inputPath -> $outputPath")
            } else {
              val inputCycles = sendTensor(dut.clock, dut.io.in, input)
              val outputCycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, s"${node.name}: $inputPath -> $outputPath")
              dut.io.out.valid.expect(false.B)
              if (parallelism == 1) dut.io.in.ready.expect(true.B)
              inputCycles + outputCycles
            }
            // The initial clock establishes the idle handshake state for the first transaction.
            val setupCycles = if (vectorIndex == 0) 1L else 0L
            val cycles = setupCycles + executionCycles
            info(s"${node.name}\nMeasured cycles: $cycles at implemented P=$parallelism")
          }
        }
      } finally {
        System.gc()
      }
    }
  }
}
