package model

import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import testHelper.ReferenceUtils._
import testHelper.TestUtils._

class ModelReferenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val model = ModelLoader.load(modelName)
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)

  behavior of s"Model $modelName"

  // --------------------------------------------------------------------------
  // Split model into blocks
  //
  // A Conv/Linear starts a new block.
  // Following ReLU/Requantize/Flatten/etc. remain in that block.
  // --------------------------------------------------------------------------

  private val blocks: Seq[Seq[ModelNode]] =
    model.nodes.foldLeft(Vector.empty[Vector[ModelNode]]) {
      case (blocks, node) if blocks.isEmpty => Vector(Vector(node))
      case (blocks, node: ConvNode) => blocks :+ Vector(node)
      case (blocks, node: LinearNode) => blocks :+ Vector(node)
      case (blocks, node) => blocks.init :+ (blocks.last :+ node)
    }

  blocks.zipWithIndex.foreach {
    case (nodes, blockIndex) =>
      val firstNode = nodes.head
      val inputInfo = nodeInputInfo(model, firstNode)
      val outputInfos = nodes.map { node =>nodeOutputInfo(model, node) }
      val vectorDirectory = nodeVectorDirectory(modelName, firstNode)
      val vectors = referenceVectorPaths(vectorDirectory).take(repetitions)

      it should s"match block $blockIndex starting at ${firstNode.name}" in {
        test(new ModelReferenceTop(model, nodes, inputInfo, outputInfos)
        ).withAnnotations(
          Seq(VerilatorBackendAnnotation)
        ) { dut =>

          for ((inputPath, _) <- vectors) {
            val suffix = inputPath.getFileName.toString.stripPrefix("input_")

            // Block input
            val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
            input.length shouldBe inputInfo.shape.product
            pokeElements(dut.io.in, input)

            // Check every node in this block
            nodes.zipWithIndex.foreach {
              case (node, nodeIndex) =>
                val outputInfo = outputInfos(nodeIndex)
                val expectedPath = nodeVectorDirectory(modelName, node).resolve(s"output_$suffix")

                val expected = readHex(expectedPath, outputInfo.bits, outputInfo.signed)
                expected.length shouldBe outputInfo.shape.product

                info(s"Checking ${node.name} for $suffix")
                expectElements(dut.io.nodes(nodeIndex), expected, s"${node.name}: $expectedPath")
                info(s"✓ Checked ${node.name} for $suffix")
            }

            // Check block output
            val lastNode = nodes.last
            val finalInfo = outputInfos.last
            val finalExpectedPath = nodeVectorDirectory(modelName, lastNode).resolve(s"output_$suffix")
            val finalExpected = readHex(finalExpectedPath, finalInfo.bits, finalInfo.signed)

            expectElements(dut.io.out, finalExpected, s"Block $blockIndex output: $finalExpectedPath")
            info(s"✓ Checked block $blockIndex for $suffix")
          }
        }
      }
  }
}