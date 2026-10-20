package testutil

import java.nio.file.{Files, Path, Paths}
import java.security.MessageDigest
import scala.jdk.CollectionConverters._
import scala.util.Using
import org.json4s.JsonDSL._
import org.json4s.native.JsonMethods.{compact, render}
import org.scalatest.flatspec.AnyFlatSpec

class ReferenceSourceSpec extends AnyFlatSpec {
  behavior of "reference source selection"

  it should "keep missing ONNX references isolated from integer and legacy vectors" in {
    assert(TestUtils.vectorDirectory("reference_source_fixture", "onnx") ==
      Paths.get("verification", "vectors", "onnx", "reference_source_fixture"))
    assert(TestUtils.vectorDirectory("reference_source_fixture", "integer") ==
      Paths.get("reference", "vectors", "reference_source_fixture"))
  }

  it should "use the selected source in the forked test JVM" in {
    info(s"Reference source in forked JVM: ${TestUtils.referenceSource}")
    assert(TestUtils.vectorDirectory("reference_source_fixture") ==
      TestUtils.vectorDirectory("reference_source_fixture", TestUtils.referenceSource))
  }

  it should "reject an unknown source instead of using integer vectors" in {
    intercept[IllegalArgumentException] {
      TestUtils.vectorDirectory("reference_source_fixture", "typo")
    }
  }

  private def withCorpus(body: (Path, Path, Path) => Unit): Unit = {
    val root = Files.createTempDirectory("nn2hl-reference-provenance-")
    try {
      val artifacts = root.resolve("artifacts")
      val model = artifacts.resolve("provenance_fixture_int8")
      val vectors = root.resolve("vectors")
      Files.createDirectories(model)
      Files.createDirectories(vectors.resolve("nodes/view"))
      Files.writeString(model.resolve("model.json"),
        """{"inputs":[{"name":"input","shape":[1,1]}],"outputs":[{"name":"output","tensor":"flat","shape":[1,1]}],
          |"quantization":{"input":{"scale":0.25,"zero_point":0,"type":"int8"},"flat":{"scale":0.25,"zero_point":0,"type":"int8"}},
          |"parameters":{"w":{"file":"weight.hex"}},"nodes":[{"name":"view","type":"Flatten","input":"input","output":"flat"}]}""".stripMargin)
      Files.writeString(model.resolve("weight.hex"), "01\n")
      Files.writeString(artifacts.resolve("provenance_fixture_int8.onnx"), "identity fixture")
      val files = for (prefix <- Seq("", "nodes/view/"); kind <- Seq("input", "output")) yield {
        val name = s"${prefix}${kind}_000.hex"
        Files.writeString(vectors.resolve(name), "01\n")
        name
      }
      def hash(path: Path): String = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
        .map(b => f"${b & 0xff}%02x").mkString
      val precision = config.NumericalPrecision.fromSystemProperties
      val manifest = ("schema_version" -> 2) ~ ("tests" -> 1) ~ ("test_indices" -> List(0)) ~
        ("model" -> "provenance_fixture_int8") ~ ("reference_source" -> "integer") ~
        ("node_reference_source" -> "integer") ~ ("onnxruntime_graph_optimization" -> "ORT_DISABLE_ALL") ~
        ("input_shape" -> List(1, 1)) ~ ("output_shape" -> List(1, 1)) ~
        ("input_quantization" -> (("scale" -> 0.25) ~ ("zero_point" -> 0) ~ ("type" -> "int8"))) ~
        ("output_quantization" -> (("scale" -> 0.25) ~ ("zero_point" -> 0) ~ ("type" -> "int8"))) ~
        ("integer_output_tensor" -> "flat") ~ ("onnx_output" -> "output") ~
        ("precision" -> (("requantize_fractional_bits" -> precision.requantizeFractionalBits) ~
          ("softmax_fractional_bits" -> precision.softmaxFractionalBits))) ~
        ("model_sha256" -> hash(model.resolve("model.json"))) ~
        ("onnx_sha256" -> hash(artifacts.resolve("provenance_fixture_int8.onnx"))) ~
        ("parameter_sha256" -> Map("weight.hex" -> hash(model.resolve("weight.hex")))) ~
        ("vector_sha256" -> files.map(name => name -> hash(vectors.resolve(name))).toMap)
      Files.writeString(vectors.resolve("reference.json"), compact(render(manifest)))
      body(artifacts, vectors, model)
    } finally {
      Using.resource(Files.walk(root)) { paths =>
        paths.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.delete)
      }
    }
  }

  private def preflight(artifacts: Path, vectors: Path, legacy: Boolean = false, source: String = "integer"): String =
    ReferenceUtils.validateReferences("provenance_fixture_int8", 1, vectors, artifacts, source, legacy)

  it should "validate a complete manifest before simulation and reject changed parameters on the next call" in {
    withCorpus { (artifacts, vectors, model) =>
      assert(preflight(artifacts, vectors).contains("provenance-validated"))
      Files.writeString(model.resolve("weight.hex"), "02\n")
      val error = intercept[IllegalArgumentException] { preflight(artifacts, vectors) }
      for (detail <- Seq("parameter_sha256", "weight.hex", "expected=", "observed=", "model=provenance_fixture_int8"))
        assert(error.getMessage.contains(detail), error.getMessage)
    }
  }

  it should "require exact canonical indices instead of taking the first available vector" in {
    withCorpus { (artifacts, vectors, _) =>
      assert(ReferenceUtils.referenceVectorPaths(vectors, 1).head._1.getFileName.toString == "input_000.hex")
      Files.move(vectors.resolve("input_000.hex"), vectors.resolve("input_001.hex"))
      assert(intercept[IllegalArgumentException] {
        ReferenceUtils.referenceVectorPaths(vectors, 1)
      }.getMessage.contains("index=0"))
      assert(intercept[IllegalArgumentException] { preflight(artifacts, vectors) }.getMessage.contains("vector file set"))
    }
  }

  it should "reject mismatched precision in the shared preflight" in {
    withCorpus { (artifacts, vectors, _) =>
      val manifest = vectors.resolve("reference.json")
      val bits = config.NumericalPrecision.fromSystemProperties.requantizeFractionalBits
      Files.writeString(manifest, Files.readString(manifest).replace(
        s"\"requantize_fractional_bits\":$bits", s"\"requantize_fractional_bits\":${bits + 1}"))
      assert(intercept[IllegalArgumentException] { preflight(artifacts, vectors) }.getMessage.contains("precision"))
    }
  }

  it should "reject altered tensor metadata even with legacy compatibility enabled" in {
    withCorpus { (artifacts, vectors, _) =>
      val manifest = vectors.resolve("reference.json")
      Files.writeString(manifest, Files.readString(manifest).replace(
        "\"input_shape\":[1,1]", "\"input_shape\":[1,2]"))
      for (legacy <- Seq(false, true)) {
        assert(intercept[IllegalArgumentException] {
          preflight(artifacts, vectors, legacy = legacy)
        }.getMessage.contains("input_shape"))
      }
    }
  }

  it should "require explicit legacy compatibility and never guess ONNX provenance" in {
    withCorpus { (artifacts, vectors, _) =>
      Files.delete(vectors.resolve("reference.json"))
      assert(intercept[IllegalArgumentException] { preflight(artifacts, vectors) }.getMessage.contains("incomplete manifest"))
      assert(preflight(artifacts, vectors, legacy = true).contains("UNVERIFIED"))
      assert(intercept[IllegalArgumentException] {
        preflight(artifacts, vectors, legacy = true, source = "onnx")
      }.getMessage.contains("ONNX legacy source separation"))
    }
  }

}
