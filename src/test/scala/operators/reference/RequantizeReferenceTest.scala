package operators.reference

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import model._
import operators._
import topHelper.DataTypes._
import testHelper.ReferenceUtils._
import testHelper.TestUtils._
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.Paths

class RequantizeReferenceTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Requantize ONNX reference"

  private val modelName = "simple_mnist_int8"
  private val model = ModelLoader.load(modelName)

  private val convNode = model.nodes.collectFirst { case node: ConvNode => node }.getOrElse(
    throw new IllegalArgumentException("Conv node not found")
  )

  private val requantNode = findRequantizeAfter(model, convNode.outputTensor)

  private val scale = requantNode.requantization.scale
  private val zeroPoint = requantNode.output.zeroPoint
  private val vectorDirectory = Paths.get("verification", "vectors", modelName, "000_conv_requantize")

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case _ => throw new IllegalArgumentException("Unsupported tensor structure")
    }

  it should "match ONNX QuantizeLinear reference vectors" in {
    val vectors = referenceVectorPaths(vectorDirectory)

    test(new Requantize(Seq(1), convNode.accumulator.bits, requantNode.output.bits, scale, zeroPoint)
    ).withAnnotations(Seq(VerilatorBackendAnnotation)
    ) { dut =>

      val inputs = getElements(dut.io.in)
      val outputs = getElements(dut.io.out)

      assert(inputs.length == 1)
      assert(outputs.length == 1)


      for ((inputPath, outputPath) <- vectors) {
        val inputValues = readSignedHex(inputPath, accumulatorBitWidth)
        val expectedValues = readSignedHex(outputPath, activationBitWidth)

        inputValues.zip(expectedValues).zipWithIndex
          .foreach { case ((input, expected), index) =>
            inputs.head.poke(input.S)
            outputs.head.expect(expected.S, s"input[$index]=$input")
          }
      }
    }
  }
}