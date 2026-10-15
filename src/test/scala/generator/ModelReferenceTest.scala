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
  require(parallelism == 1, "ModelReferenceTest measures the implemented P=1 execution; P>1 values are projections only")

  println(s"Testing model: $modelName")
  println(s"Selected model reference source: $referenceSource; node references: integer")
  private val model = ModelLoader.load(modelName)

  model.nodes.foreach { node =>
    it should s"match the reference for ${node.name}" in {
      val inputInfo = nodeInputInfo(model, node)
      val outputInfo = nodeOutputInfo(model, node)
      val vectorDirectory = nodeVectorDirectory(modelName, node)
      val vectors = referenceVectorPaths(vectorDirectory).take(repetitions)
      require(vectors.size == repetitions,
        s"Expected $repetitions node vectors in $vectorDirectory, found ${vectors.size}")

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

          for (((inputPath, outputPath), vectorIndex) <- vectors.zipWithIndex) {
            val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
            val expected = readHex(outputPath, outputInfo.bits, outputInfo.signed)

            input.length shouldBe inputInfo.shape.product
            expected.length shouldBe outputInfo.shape.product

            val maxCycles = timeoutCycles(model, node, parallelism)

            val executionCycles = if (isStreamingNode(node)) {
              transferTensor(dut.clock, dut.io.in, dut.io.out, input, expected, s"${node.name}: $inputPath -> $outputPath")
            } else {
              val inputCycles = sendTensor(dut.clock, dut.io.in, input)
              val outputCycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, s"${node.name}: $inputPath -> $outputPath")
              dut.io.out.valid.expect(false.B)
              dut.io.in.ready.expect(true.B)
              inputCycles + outputCycles
            }
            // The initial clock establishes the idle handshake state for the first transaction.
            val setupCycles = if (vectorIndex == 0) 1L else 0L
            val cycles = setupCycles + executionCycles
            info(s"${node.name}\n${formatCycleCount(cycles, parallelism)}")
          }
        }
      } finally {
        System.gc()
      }
    }
  }
}
