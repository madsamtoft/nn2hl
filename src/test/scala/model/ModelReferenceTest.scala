package model

import java.nio.file.Paths

import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import testHelper._
import testHelper.ReferenceUtils._
import testHelper.TestUtils._

class ModelReferenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val model = ModelLoader.load(modelName)

  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)

  behavior of s"Model $modelName"

  it should "match all node and model references" in {
    val inputInfo = tensorInfo(model, model.inputs.head.name)
    val outputTensor = model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    val outputInfo = tensorInfo(model, outputTensor)
    val modelDirectory = Paths.get("verification", "vectors", modelName)
    val vectors = referenceVectorPaths(modelDirectory).take(repetitions)

    test(new ModelReferenceTop(modelName)
    ).withAnnotations(Seq(VerilatorBackendAnnotation)
    ) { dut =>
      for ((inputPath, modelOutputPath) <- vectors) {

        val suffix = inputPath.getFileName.toString.stripPrefix("input_")

        val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
        pokeElements(dut.io.in, input)

        // -----------------------------------------
        // Check every node
        // -----------------------------------------

        model.nodes.zipWithIndex.foreach {
          case (node, nodeIndex) =>
            val outputInfo = nodeOutputInfo(model, node)
            val expectedPath = nodeVectorDirectory(modelName, node).resolve(s"output_$suffix")

            val expected = readHex(expectedPath, outputInfo.bits, outputInfo.signed)
            expected.length shouldBe outputInfo.shape.product
            expectElements(dut.io.nodes(nodeIndex), expected, s"${node.name}: $expectedPath")
            info(s"✓ Checked ${node.name}")
        }

        // -----------------------------------------
        // Check final model output
        // -----------------------------------------

        val expectedOutput = readHex(modelOutputPath, outputInfo.bits, outputInfo.signed)
        expectElements(dut.io.out, expectedOutput, s"Model output: $modelOutputPath")
      }
    }
  }
}