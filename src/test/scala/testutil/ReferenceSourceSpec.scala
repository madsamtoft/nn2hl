package testutil

import java.nio.file.Paths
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
}
