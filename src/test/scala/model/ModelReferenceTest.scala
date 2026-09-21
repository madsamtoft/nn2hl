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

      try{
        test(new NodeTop(model, node, inputInfo.shape, inputInfo.bits, outputInfo.shape,
          outputInfo.bits, operatorMacs)
        ).withAnnotations(Seq(
          VerilatorBackendAnnotation,
          VerilatorFlags(Seq("--output-split", "20000", "--output-split-cfuncs", "20000")))
        ) { dut =>
          dut.clock.setTimeout(0)

          dut.io.start.poke(false.B)
          dut.clock.step()

          for ((inputPath, outputPath) <- vectors) {
            val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
            val expected = readHex(outputPath, outputInfo.bits, outputInfo.signed)

            input.length shouldBe inputInfo.shape.product
            expected.length shouldBe outputInfo.shape.product

            val expectedNodeCycles = expectedCycles(model, node, operatorMacs)
            val maxCycles = timeoutCycles(model, node, operatorMacs)

            // Keep input stable until done
            pokeElements(dut.io.in, input)

            // Start node
            dut.io.start.poke(true.B)

            if (dut.io.done.peek().litToBoolean) {
              // Combinational node
              expectElements(dut.io.out, expected, s"$inputPath -> $outputPath")
              dut.io.start.poke(false.B)
              dut.clock.step()
            } else {
              // Sequential node, e.g. Conv
              dut.clock.step()
              dut.io.start.poke(false.B)

              var cycles = 1L

              while (!dut.io.done.peek().litToBoolean && (cycles < maxCycles)) {
                dut.clock.step()
                cycles += 1
              }

              withClue(s"${node.name} did not finish within $maxCycles cycles") {
                dut.io.done.peek().litToBoolean shouldBe true
              }

              info(s"${node.name} completed in $cycles cycles" + s"(expected $expectedNodeCycles)")

              expectElements(dut.io.out, expected, s"$inputPath -> $outputPath")

              // Advance past the done pulse
              dut.clock.step()
            }
          }
        }
      } finally {
        System.gc()
      }
    }
  }
}