package model

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ConvLayerInfoTest extends AnyFlatSpec with Matchers {
  behavior of "ConvLayerInfo"

  private def withDocument(text: String)(check: String => Unit): Unit = {
    val path = Files.createTempFile("conv-layers-", ".json")
    try {
      Files.write(path, text.getBytes(StandardCharsets.UTF_8))
      check(path.toString)
    } finally {
      Files.deleteIfExists(path)
    }
  }

  private val minimalLayer =
    """{"name":"one","inChannels":1,"outChannels":1,"pixelX":1,"pixelY":1,"kernelSize":1,"weights":[-128],"bias":[2147483647]}"""

  private def document(layer: String = minimalLayer): String =
    s"""{"schemaVersion":1,"layers":[$layer]}"""

  it should "load the two-layer example and derive tensor sizes" in {
    val layers = ConvLayerInfo.load("config/conv_layers.json")
    layers.size shouldBe 2
    layers.head.inputElements shouldBe 16
    layers.head.outputWidth shouldBe 3
    layers.head.outputHeight shouldBe 3
    layers.head.outputElements shouldBe 9
    layers.head.weightElements shouldBe 4
    layers.head.requantizationScale shouldBe 0.5
    layers.last.outputElements shouldBe 4
    layers.last.weights shouldBe Vector(1, -1, 0, 1).map(BigInt(_))
    layers.last.bias shouldBe Vector(BigInt(-1))
  }

  it should "supply defaults and preserve signed parameter boundaries" in {
    withDocument(document()) { path =>
      val layer = ConvLayerInfo.load(path).head
      layer.stride shouldBe 1
      layer.padding shouldBe 0
      layer.requantizationScale shouldBe 1.0
      layer.relu shouldBe false
      layer.weights shouldBe Vector(BigInt(-128))
      layer.bias shouldBe Vector(BigInt(Int.MaxValue))
    }
  }

  it should "reject unsupported schemas, empty programs and malformed fields" in {
    val invalidDocuments = Seq(
      document().replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
      """{"schemaVersion":1,"layers":[]}""",
      """{"schemaVersion":1,"layers":{}}""",
      document(minimalLayer.replace("\"inChannels\":1", "\"inChannels\":1.5")),
      document(minimalLayer.replace("\"kernelSize\":1", "\"kernelSize\":2147483648")),
      document(minimalLayer.replace("\"weights\":[-128]", "\"weights\":[1.5]")),
      document(minimalLayer.replace("\"bias\":[2147483647]", "\"bias\":null")),
      document(minimalLayer.replace("\"name\":\"one\"", "\"name\":\"one\",\"outputZeroPoint\":1")),
      document(minimalLayer.replace("\"name\":\"one\"", "\"name\":\"one\",\"relu\":\"false\""))
    )
    invalidDocuments.foreach { text =>
      withDocument(text) { path =>
        intercept[IllegalArgumentException](ConvLayerInfo.load(path))
      }
    }
  }

  it should "reject invalid dimensions, counts and signed ranges" in {
    val base = ConvLayerInfo.load("config/conv_layers.json").head
    val invalidLayers = Seq(
      base.copy(inChannels = 0),
      base.copy(pixelX = 0),
      base.copy(kernelSize = 5),
      base.copy(stride = 0),
      base.copy(padding = -1),
      base.copy(pixelX = Int.MaxValue, padding = 1),
      base.copy(inChannels = Int.MaxValue),
      base.copy(weights = base.weights.drop(1)),
      base.copy(bias = Vector.empty),
      base.copy(weights = Vector.fill(4)(BigInt(128))),
      base.copy(weights = Vector.fill(4)(BigInt(-129))),
      base.copy(bias = Vector(BigInt(Int.MaxValue) + 1)),
      base.copy(bias = Vector(BigInt(Int.MinValue) - 1))
    )
    invalidLayers.foreach { layer =>
      intercept[IllegalArgumentException](ConvLayerInfo.validateProgram(Seq(layer)))
    }
  }

  it should "reject adjacent layers with mismatched spatial dimensions or channels" in {
    val layers = ConvLayerInfo.load("config/conv_layers.json")
    intercept[IllegalArgumentException] {
      ConvLayerInfo.validateProgram(Seq(layers.head, layers.last.copy(pixelX = 4)))
    }
    intercept[IllegalArgumentException] {
      ConvLayerInfo.validateProgram(Seq(layers.head,
        layers.last.copy(inChannels = 2, weights = layers.last.weights ++ layers.last.weights)))
    }
  }

  it should "reject scales that cannot be represented by a positive Q30 multiplier" in {
    val base = ConvLayerInfo.load("config/conv_layers.json").head
    Seq(0.0, -1.0, Double.NaN, Double.PositiveInfinity, 1e-30, 1e20).foreach { scale =>
      intercept[IllegalArgumentException] {
        ConvLayerInfo.validateProgram(Seq(base.copy(requantizationScale = scale)))
      }
    }
    ConvLayerInfo.validateProgram(Seq(base.copy(requantizationScale = 1.0 / (1L << 30))))
  }
}
