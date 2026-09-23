package model

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class TinyConvModelLoaderTest extends AnyFlatSpec with Matchers {
  private val modelPath = Paths.get("artifacts", "tiny_conv_int8", "model.json")
  private lazy val model = {
    require(Files.isRegularFile(modelPath),
      "Export tiny_conv first: python -m training.extract --model tiny_conv")
    ModelLoader.load("tiny_conv_int8")
  }

  private def rawHex(path: Path): Vector[BigInt] =
    Files.readAllLines(path).asScala.map(_.trim)
      .filter(line => line.nonEmpty && !line.startsWith("#"))
      .map(line => BigInt(line.stripPrefix("0x").stripPrefix("0X"), 16)).toVector

  private def closeScale(actual: Double, expected: Double): Unit = {
    java.lang.Double.isFinite(actual) shouldBe true
    actual should be > 0.0
    actual shouldBe (expected +- (math.abs(expected) * 1e-12))
  }

  behavior of "ModelLoader with the tiny convolution export"

  it should "load the tensor shapes and connect Conv to Requantize" in {
    model.name shouldBe "tiny_conv_int8"
    model.inputs.map(_.shape) shouldBe Seq(Seq(1, 1, 4, 4))
    model.outputs.map(_.shape) shouldBe Seq(Seq(1, 1, 3, 3))
    model.nodes.map(_.nodeType) shouldBe Seq("Conv", "Requantize")
    val conv = model.nodes.head.asInstanceOf[ConvNode]
    val requant = model.nodes(1).asInstanceOf[RequantizeNode]
    conv.inputTensor shouldBe model.inputs.head.name
    requant.inputTensor shouldBe conv.outputTensor
    requant.outputTensor shouldBe model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    conv.outputShape shouldBe Seq(1, 3, 3)
    conv.weight.shape shouldBe Seq(1, 1, 2, 2)
    conv.bias.shape shouldBe Seq(1)
    conv.attributes shouldBe ConvAttributes(Seq(1, 1), 1, Seq(2, 2), Seq(0, 0, 0, 0), Seq(1, 1))
  }

  it should "preserve signed HEX values and OIHW indexing without hardcoding trained weights" in {
    model.parameterFormat shouldBe ParameterFormat("twos_complement", 1)
    val conv = model.nodes.head.asInstanceOf[ConvNode]
    val weight = model.parameter(conv.weight.name)
    val bias = model.parameter(conv.bias.name)
    weight.values.size shouldBe 4
    bias.values.size shouldBe 1
    weight.bits shouldBe 8
    bias.bits shouldBe 32
    for (parameter <- Seq(weight, bias)) {
      parameter.signed shouldBe true
      parameter.zeroPoint shouldBe 0
      val modulus = BigInt(1) << parameter.bits
      all(parameter.values) should be >= -(modulus / 2)
      all(parameter.values) should be < (modulus / 2)
      parameter.values.map(value => (value + modulus) % modulus) shouldBe rawHex(parameter.file)
    }
    (for (y <- 0 until 2; x <- 0 until 2) yield weight(0, 0, y, x)) shouldBe weight.values
    bias(0) shouldBe bias.values.head
  }

  it should "preserve the signed INT8 contract and consistent quantization scales" in {
    val conv = model.nodes.head.asInstanceOf[ConvNode]
    val requant = model.nodes(1).asInstanceOf[RequantizeNode]
    for (tensor <- Seq(conv.input, requant.output)) {
      tensor.bits shouldBe 8
      tensor.signed shouldBe true
      tensor.zeroPoint shouldBe 0
      java.lang.Double.isFinite(tensor.scale) shouldBe true
      tensor.scale should be > 0.0
      model.quantization(tensor.tensor).scale shouldBe tensor.scale
    }
    conv.weight.bits shouldBe 8
    conv.weight.signed shouldBe true
    conv.weight.zeroPoint shouldBe 0
    conv.bias.bits shouldBe 32
    conv.bias.signed shouldBe true
    conv.accumulator.bits shouldBe 32
    conv.accumulator.signed shouldBe true
    closeScale(conv.weight.scale, model.parameter(conv.weight.name).scale)
    val accumulatorScale = conv.input.scale * conv.weight.scale
    closeScale(conv.accumulator.scale, accumulatorScale)
    closeScale(conv.bias.scale, accumulatorScale)
    closeScale(model.parameter(conv.bias.name).scale, accumulatorScale)
    closeScale(requant.requantization.scale, accumulatorScale / requant.output.scale)
  }

  // Use copies of this export to test signed boundaries independently of the
  // values produced by training. Never modify the real exported parameters.
  private def withParameterCopies(weights: String, bias: String)(check: Path => Unit): Unit = {
    val conv = model.nodes.head.asInstanceOf[ConvNode]
    val directory = Files.createTempDirectory("tiny-conv-loader-")
    val jsonPath = directory.resolve("model.json")
    val weightPath = directory.resolve(conv.weight.file)
    val biasPath = directory.resolve(conv.bias.file)
    try {
      Files.copy(modelPath, jsonPath)
      Files.writeString(weightPath, weights)
      Files.writeString(biasPath, bias)
      check(jsonPath)
    } finally {
      Seq(weightPath, biasPath, jsonPath, directory).foreach(path => Files.deleteIfExists(path))
    }
  }

  it should "decode signed INT8 and INT32 boundary values" in {
    withParameterCopies("80\nFF\n00\n7F\n", "80000000\n") { path =>
      val loaded = ModelLoader.loadFrom(path)
      val conv = loaded.nodes.head.asInstanceOf[ConvNode]
      loaded.parameter(conv.weight.name).values shouldBe Vector(-128, -1, 0, 127).map(BigInt(_))
      loaded.parameter(conv.bias.name).values shouldBe Vector(BigInt(Int.MinValue))
    }
  }

  it should "reject a truncated weight file" in {
    withParameterCopies("01\n00\n01\n", "00000000\n") { path =>
      val error = intercept[IllegalArgumentException](ModelLoader.loadFrom(path))
      error.getMessage should include ("expected 4 values, found 3")
    }
  }
}
