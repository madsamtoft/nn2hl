package generator

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import model.{ModelLoader, RequantizeNode}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import testutil.ReferenceUtils._
import testutil.TestUtils._
import testutil._

class ModelReferenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)

  require(repetitions > 0, s"Expected a positive reference vector count, got $repetitions")

  println(s"Testing model: $modelName")
  private val model = ModelLoader.load(modelName)

  model.nodes.foreach { node =>
    it should s"match the reference for ${node.name}" in {
      val inputInfo = nodeInputInfo(model, node)
      val outputInfo = nodeOutputInfo(model, node)
      val vectorDirectory = nodeVectorDirectory(modelName, node)
      val vectors = referenceVectorPaths(vectorDirectory).take(repetitions)

      println(s"Compiling node: ${node.name}")

      try {
        test(new NodeTop(model, node, inputInfo.shape, inputInfo.bits, outputInfo.shape,
          outputInfo.bits, parallelism)).withAnnotations(Seq(
          WriteVcdAnnotation,
          VerilatorBackendAnnotation,
          VerilatorFlags(Seq("--output-split", "20000", "--output-split-cfuncs", "20000")
          ))) { dut =>
          dut.clock.setTimeout(0)

          // Initial handshake state
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.clock.step()

          for ((inputPath, outputPath) <- vectors) {
            val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
            val expected = readHex(outputPath, outputInfo.bits, outputInfo.signed)

            input.length shouldBe inputInfo.shape.product
            expected.length shouldBe outputInfo.shape.product

            val expectedNodeCycles = expectedCycles(model, node, parallelism)
            val maxCycles = timeoutCycles(model, node, parallelism)

            // Fixed-point requantization may differ from the software reference by one output integer due to rounding.
            val tolerance = if (node.isInstanceOf[RequantizeNode]) BigInt(1) else BigInt(0)

            if (expectedNodeCycles == 0) {
              transferTensor(dut.clock, dut.io.in, dut.io.out, input, expected,
                s"${node.name}: $inputPath -> $outputPath", tolerance = tolerance)

            } else {
              sendTensor(dut.clock, dut.io.in, input)
              val cycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles,
                s"${node.name}: $inputPath -> $outputPath", stallFirstTransferCycles = 0,
                tolerance = tolerance)

              info(s"${node.name} produced output in $cycles cycles " + s"(expected $expectedNodeCycles)")
              dut.io.out.valid.expect(false.B)
              dut.io.in.ready.expect(true.B)
            }
          }
        }
      } finally {
        System.gc()
      }
    }
  }
}
