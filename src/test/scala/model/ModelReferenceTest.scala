package model

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import testHelper.TestUtils._
import testHelper.ReferenceUtils._
import testHelper._

class ModelReferenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val operatorMacs = sys.props.get("operatorMacs").map(_.toInt).getOrElse(1)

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
                         outputInfo.bits, operatorMacs)
        ).withAnnotations(Seq(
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

            val expectedNodeCycles = expectedCycles(model, node, operatorMacs)
            val maxCycles = timeoutCycles(model, node, operatorMacs)

            // Drive input
            pokeElements(dut.io.in.bits, input)

            if (expectedNodeCycles == 0) {

              // ============================================================
              // Combinational node
              // ============================================================

              // Ready must propagate backwards through the operator
              dut.io.out.ready.poke(true.B)
              dut.io.in.ready.expect(true.B)
              dut.io.in.valid.poke(true.B)

              // Combinational valid/data should be available immediately
              dut.io.out.valid.expect(true.B)

              expectElements(dut.io.out.bits, expected, s"$inputPath -> $outputPath")

              // Complete the transfer
              dut.clock.step()

              dut.io.in.valid.poke(false.B)
              dut.io.out.ready.poke(false.B)

            } else {

              // ============================================================
              // Sequential node, e.g. Conv
              // ============================================================

              // Do not consume output until after checking it
              dut.io.out.ready.poke(false.B)

              // Node should initially accept an input
              dut.io.in.ready.expect(true.B)

              // Input transaction
              dut.io.in.valid.poke(true.B)
              dut.clock.step()
              dut.io.in.valid.poke(false.B)

              var cycles = 1L

              // Wait for output valid
              while (!dut.io.out.valid.peek().litToBoolean && cycles < maxCycles) {
                dut.clock.step()
                cycles += 1
              }

              withClue(s"${node.name} did not produce output " + s"within $maxCycles cycles") {
                dut.io.out.valid.peek().litToBoolean shouldBe true
              }

              info(s"${node.name} produced output in $cycles cycles " + s"(expected $expectedNodeCycles)")

              // Check result while producer is holding valid
              expectElements(dut.io.out.bits, expected, s"$inputPath -> $outputPath")

              dut.io.out.valid.expect(true.B)

              // ------------------------------------------------------------
              // Consume output
              // ------------------------------------------------------------

              dut.io.out.ready.poke(true.B)
              dut.clock.step()
              dut.io.out.ready.poke(false.B)

              // Sequential node should have returned to idle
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