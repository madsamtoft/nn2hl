package model

import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import testHelper.TestUtils._
import testHelper.ReferenceUtils._
import testHelper._

class ModelReferenceTest
  extends AnyFlatSpec
    with ChiselScalatestTester
    with Matchers {

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)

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
        test(new NodeTop(model, node, inputInfo.shape, inputInfo.bits, outputInfo.shape, outputInfo.bits)
        ).withAnnotations(Seq(
          VerilatorBackendAnnotation,
          VerilatorFlags(Seq("--output-split", "20000", "--output-split-cfuncs", "20000")))
        ) { dut =>

          for ((inputPath, outputPath) <- vectors) {
            val input = readHex(inputPath, inputInfo.bits, inputInfo.signed)
            val expected = readHex(outputPath, outputInfo.bits, outputInfo.signed)

            input.length shouldBe inputInfo.shape.product
            expected.length shouldBe outputInfo.shape.product

            pokeElements(dut.io.in, input)
            expectElements(dut.io.out, expected, s"$inputPath -> $outputPath")
          }
        }
      } finally {
        System.gc()
      }
    }
  }
}