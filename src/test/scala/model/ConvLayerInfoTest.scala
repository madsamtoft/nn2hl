package model

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ConvLayerInfoTest extends AnyFlatSpec with Matchers {
  private def read(layer: String): Vector[ConvLayerInfo] = {
    val path = Files.createTempFile("conv-info-", ".json")
    try {
      Files.write(path, ("""{"schemaVersion":1,"layers":[""" + layer + "]}").getBytes(StandardCharsets.UTF_8))
      ConvLayerInfo.load(path.toString)
    } finally Files.deleteIfExists(path)
  }
  private val fields = """"name":"example","inChannels":1,"outChannels":2,"pixelX":4,"pixelY":4,"kernelSize":2"""
  private def entry(extra: String = ""): String = "{" + fields + extra + "}"

  it should "load configuration without weights and default the shared bias to zero" in {
    val layer = read(entry()).head
    layer.bias shouldBe 0
    layer.outputWidth shouldBe 3
    layer.outputHeight shouldBe 3
    layer.outputElements shouldBe 18
    layer.stride shouldBe 1
    layer.padding shouldBe 0
    layer.requantizationScale shouldBe 1.0
    layer.relu shouldBe false
  }
  it should "accept one signed INT32 bias regardless of output channel count" in {
    for (bias <- Seq(Int.MinValue, -1, 0, Int.MaxValue)) {
      read(entry(s",\"bias\":$bias")).head.bias shouldBe bias
    }
  }
  it should "reject array biases, out-of-range biases, and inline weights" in {
    for (extra <- Seq(
      """, "bias":[1]""", """, "bias":2147483648""",
      """, "bias":-2147483649""", """, "bias":1.5""",
      """, "bias":null""", """, "weights":[1,0,0,1]""")) {
      intercept[IllegalArgumentException](read(entry(extra)))
    }
  }
  it should "validate dimensions and layer connections without weight counts" in {
    val first = read(entry()).head
    val next = first.copy(name = "next", inChannels = 2, outChannels = 3, pixelX = 3, pixelY = 3, bias = -1)
    ConvLayerInfo.validateProgram(Seq(first, next))
    for (bad <- Seq(first.copy(inChannels = 0), first.copy(pixelX = 0),
      first.copy(kernelSize = 5), first.copy(stride = 0), first.copy(padding = -1))) {
      intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq(bad)))
    }
    intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq(first, next.copy(inChannels = 1))))
    intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq(first, next.copy(pixelX = 4))))
    intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq.empty))
  }
  it should "reject unrepresentable requantization scales" in {
    val layer = read(entry()).head
    for (scale <- Seq(0.0, -1.0, Double.NaN, Double.PositiveInfinity, 1e-30, 1e20)) {
      intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq(layer.copy(requantizationScale = scale))))
    }
  }
  it should "load the editable JSON document without parameter arrays" in {
    val layers = ConvLayerInfo.load("config/conv_layers.json")
    layers should not be empty
    ConvLayerInfo.validateProgram(layers)
  }
}
