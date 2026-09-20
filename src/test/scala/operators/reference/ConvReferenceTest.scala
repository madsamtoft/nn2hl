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

class ConvReferenceTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv ONNX reference"

  private val modelName = "simple_mnist_int8"
  private val model = ModelLoader.load(modelName)
  private val convNode = model.nodes(0).asInstanceOf[ConvNode]
  private val inputShape = model.inputs.head.shape
  private val inChannels = inputShape(1)
  private val inputHeight = inputShape(2)
  private val inputWidth = inputShape(3)
  private val weightShape = convNode.weight.shape
  private val outChannels = weightShape(0)
  private val kernelSize = weightShape(2)
  private val stride = convNode.attributes.strides.head
  private val padding = convNode.attributes.pads.head
  private val outputHeight = ((inputHeight + 2 * padding - kernelSize) / stride) + 1
  private val outputWidth = ((inputWidth + 2 * padding - kernelSize) / stride) + 1
  private val outputShape = Seq(outChannels, outputHeight, outputWidth)
  private val weights = model.parameter(convNode.weight.name)
  private val bias = model.parameter(convNode.bias.name)
  private val vectorDirectory = Paths.get("verification", "vectors", modelName, "000_conv")

  it should "match all ONNX reference vectors" in {
    val vectors = referenceVectorPaths(vectorDirectory)

    test(new Module {
      val io = IO(new Bundle {
        val in = Input(Vec(inChannels, Vec(inputHeight, Vec(inputWidth, SInt(activationBitWidth.W)))))
        val out = Output(topHelper.TensorUtils.tensor(outputShape, SInt(activationBitWidth.W)))
      })

      val conv = Module(new Conv(inChannels, outChannels,
        inputHeight, inputWidth, kernelSize, stride, padding))

      conv.io.in := io.in

      for { oc <- 0 until outChannels; ic <- 0 until inChannels
            kh <- 0 until kernelSize; kw <- 0 until kernelSize } {
        conv.io.weights(oc)(ic)(kh)(kw) := weights(oc, ic, kh, kw).S(weightBitWidth.W)
      }

      for (oc <- 0 until outChannels) {
        conv.io.bias(oc) := bias(oc).S(biasBitWidth.W)
      }

      val relu = Module(new ReLu(outputShape))

      relu.io.in := conv.io.out

      private val requantNode = findRequantizeAfter(model, convNode.outputTensor)
      val requant = Module(new Requantize( outputShape, convNode.accumulator.bits, requantNode.output.bits, requantNode.requantization.scale, requantNode.output.zeroPoint))

      requant.io.in := relu.io.out
      io.out := requant.io.out
    }).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
      val outputs = dut.io.out.asInstanceOf[Vec[_]].getElements
        .flatMap {
          case vec: Vec[_] => vec.getElements.flatMap {
            case inner: Vec[_] => inner.getElements.map(_.asInstanceOf[SInt])
            case _ => Seq.empty
          }
          case _ => Seq.empty
        }

      assert(outputs.length == outputShape.product)

      for ((inputPath, outputPath) <- vectors) withClue(s"$inputPath -> $outputPath: ") {
        val input = readSignedHex(inputPath, activationBitWidth)
        val expected = readSignedHex(outputPath, activationBitWidth)

        assert(input.length == inChannels * inputHeight * inputWidth, "Incorrect input vector length")
        assert(expected.length == outputShape.product, "Incorrect output vector length")

        var index = 0

        for { c <- 0 until inChannels; h <- 0 until inputHeight; w <- 0 until inputWidth } {
          dut.io.in(c)(h)(w).poke(input(index).S)
          index += 1
        }

        outputs.zip(expected).zipWithIndex.foreach { case ((out, value), i) =>
          out.expect(value.S, s"$inputPath -> $outputPath output[$i]")
        }
        checkpoint()
      }
    }

    info(s"Checked ${vectors.size} reference vectors")
  }
}
