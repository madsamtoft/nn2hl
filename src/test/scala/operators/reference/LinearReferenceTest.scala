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

class LinearReferenceTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Linear ONNX reference"

  private val modelName = "simple_mnist_int8"
  private val model = ModelLoader.load(modelName)
  private val linearNode = model.nodes(2).asInstanceOf[LinearNode]
  private val weightShape = linearNode.weight.shape
  private val outFeatures = weightShape(0)
  private val inFeatures = weightShape(1)
  private val weights = model.parameter(linearNode.weight.name)
  private val bias = model.parameter(linearNode.bias.name)
  private val vectorDirectory = Paths.get("verification", "vectors", modelName, "002_linear")

  it should "match all ONNX reference vectors" in {
    val vectors = referenceVectorPaths(vectorDirectory)

    test(new Module {
      val io = IO(new Bundle {
        val in = Input(Vec(inFeatures, SInt(activationBitWidth.W)))
        val out = Output(Vec(outFeatures, SInt(activationBitWidth.W)))
      })

      val linear = Module(new Linear(inFeatures, outFeatures))

      linear.io.in := io.in

      for { out <- 0 until outFeatures; in <- 0 until inFeatures } {
        linear.io.weights(out)(in) := weights(out, in).S(weightBitWidth.W)
      }

      for (out <- 0 until outFeatures) {
        linear.io.bias(out) := bias(out).S(biasBitWidth.W)
      }

      private val linearNode =
        model.nodes.collectFirst { case node: LinearNode => node }.getOrElse(
          throw new IllegalArgumentException("Linear node not found")
        )

      private val requantNode = findRequantizeAfter(model, linearNode.outputTensor)

      val requant = Module(new Requantize(Seq(outFeatures), accumulatorBitWidth, activationBitWidth,
        requantNode.requantization.scale, requantNode.output.zeroPoint))

      requant.io.in := linear.io.out
      io.out := requant.io.out
    }).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
      for ((inputPath, outputPath) <- vectors) {
        withClue(s"$inputPath -> $outputPath: ") {
          val input = readSignedHex(inputPath, activationBitWidth)
          val expected = readSignedHex(outputPath, activationBitWidth)
          assert(input.size == inFeatures, s"Expected $inFeatures inputs, got ${input.size}")
          assert(expected.size == outFeatures, s"Expected $outFeatures outputs, got ${expected.size}")

          for (i <- input.indices) {
            dut.io.in(i).poke(input(i).S)
          }

          for (i <- expected.indices) {
            dut.io.out(i).expect(expected(i).S, s"$inputPath -> $outputPath output[$i]")
          }
          checkpoint()
        }
      }
    }

    info(s"Checked ${vectors.size} reference vectors")
  }
}
