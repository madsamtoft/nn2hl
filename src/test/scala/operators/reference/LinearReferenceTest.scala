package operators.reference

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import model._
import operators._
import topHelper.DataTypes._
import testHelper.ReferenceUtils._
import org.scalatest.flatspec.AnyFlatSpec

import java.nio.file.{Files, Paths}
import scala.jdk.CollectionConverters._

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

  private val tests =
    Files.list(vectorDirectory).iterator().asScala
      .filter(_.getFileName.toString.startsWith("input_"))
      .toSeq.sortBy(_.getFileName.toString)

  for ((inputPath, testIndex) <- tests.zipWithIndex) {

    it should s"match ONNX reference - test $testIndex" in {

      val outputPath =
        vectorDirectory.resolve(
          f"output_$testIndex%03d.hex"
        )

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

          val requant = Module(new Requantize(Seq(outFeatures), accumulatorBitWidth, activationBitWidth,
            linearNode.requantization.scale, linearNode.output.zeroPoint))

          requant.io.in := linear.io.out
          io.out := requant.io.out
        }
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>

        val input = readSignedHex(inputPath, activationBitWidth)
        val expected = readSignedHex(outputPath, activationBitWidth)

        for (i <- input.indices) {
          dut.io.in(i).poke(input(i).S)
        }

        for (i <- expected.indices) {
          dut.io.out(i).expect(expected(i).S)
        }
      }
    }
  }
}