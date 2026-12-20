import contextlib
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper

import generate_reference as generator
from reference import io as reference_io
from reference.onnx_reference import quantize_reference, requantize_reference
from reference.provenance import validate_references, ProvenanceError


class RequantizeReferenceTest(unittest.TestCase):
    def test_multiplier_rounds_half_up_but_product_rounds_to_even(self):
        # With two fractional bits, 0.625 gives a multiplier of 2.5 -> 3.
        values = np.array([-6, -2, 2, 6], np.int32)
        np.testing.assert_array_equal(
            requantize_reference(values, 0.625, 0, 2), [-4, -2, 2, 4])
        np.testing.assert_array_equal(
            requantize_reference(values, np.nextafter(0.625, 0.0), 0, 2), [-3, -1, 1, 3])

    def test_smallest_representable_multiplier(self):
        np.testing.assert_array_equal(
            requantize_reference(np.array([4]), 0.125, 0, 2), [1])
        with self.assertRaisesRegex(ValueError, "too small"):
            requantize_reference(np.array([4]), np.nextafter(0.125, 0.0), 0, 2)


class ReferenceSourceTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        root = Path(self.temporary.name)
        self.artifacts = root / "artifacts"
        self.verification = root / "verification"
        self.model = "fixture_int8"
        model_dir = self.artifacts / self.model
        model_dir.mkdir(parents=True)
        self.metadata = {
            "inputs": [{"name": "input", "shape": [1, 2, 2]}],
            "outputs": [{"name": "output", "tensor": "flat", "shape": [1, 4]}],
            "quantization": {
                "input": {"scale": 1.0, "zero_point": 0, "type": "int8"},
                "flat": {"scale": 2.0, "zero_point": 0, "type": "int8"},
            },
            "parameters": {},
            "nodes": [{"name": "Flatten", "type": "Flatten", "input": "input", "output": "flat"}],
        }
        (model_dir / "model.json").write_text(json.dumps(self.metadata))
        self.onnx_path = self.artifacts / f"{self.model}.onnx"
        self.write_onnx()
        for target, value in [
            ("generate_reference.ARTIFACTS", self.artifacts),
            ("generate_reference.VERIFICATION", self.verification),
            ("reference.io.ARTIFACTS", self.artifacts),
        ]:
            patcher = patch(target, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.config = {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24}

    def write_onnx(self, negate=False):
        # A real post-Flatten Q/DQ changes values; the integer Flatten is a pass-through.
        nodes = [
            helper.make_node("Flatten", ["input"], ["flat"], axis=1),
            helper.make_node("QuantizeLinear", ["flat", "scale", "zero"], ["quantized"]),
            helper.make_node("DequantizeLinear", ["quantized", "scale", "zero"],
                             ["dequantized" if negate else "output"]),
        ]
        if negate:
            nodes.append(helper.make_node("Neg", ["dequantized"], ["output"]))
        graph = helper.make_graph(nodes, "reference_source_fixture",
            [helper.make_tensor_value_info("input", TensorProto.FLOAT, [1, 2, 2])],
            [helper.make_tensor_value_info("output", TensorProto.FLOAT, [1, 4])],
            initializer=[numpy_helper.from_array(np.array(2.0, np.float32), "scale"),
                         numpy_helper.from_array(np.array(0, np.int8), "zero")])
        model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], ir_version=8)
        onnx.checker.check_model(model)
        onnx.save(model, self.onnx_path)

    def generate(self, source=None):
        log = io.StringIO()
        with contextlib.redirect_stdout(log):
            args = (self.model, 2, 42, self.config)
            generator.generate_model(*args, **({} if source is None else {"reference_source": source}))
        return log.getvalue()

    def directory(self, source="integer"):
        root = self.verification / "vectors"
        return (root / "onnx" if source == "onnx" else root) / self.model

    def vectors(self, source="integer"):
        directory = self.directory(source)
        return {str(p.relative_to(directory)): p.read_bytes() for p in directory.rglob("*.hex")}

    def test_default_is_integer_and_preserves_integer_bytes(self):
        self.assertEqual(generator.parse_args(["--model", self.model]).reference_source, "integer")
        log = self.generate()
        before = self.vectors()
        rng = np.random.default_rng(42)
        for index in range(2):
            values = rng.integers(-128, 128, size=[1, 2, 2], dtype=np.int16).astype(np.int8)
            expected = "".join(f"{int(v) & 255:02X}\n" for v in values.reshape(-1)).encode()
            self.assertEqual(before[f"input_{index:03d}.hex"], expected)
            self.assertEqual(before[f"output_{index:03d}.hex"], expected)
            self.assertEqual(before[f"nodes/Flatten/output_{index:03d}.hex"], expected)
        self.generate("integer")
        self.assertEqual(before, self.vectors())
        self.assertIn("Model reference source: integer; node references: integer", log)

    def test_onnx_uses_original_graph_output_and_keeps_integer_nodes(self):
        self.write_onnx(negate=True)
        self.generate("integer")
        integer = self.vectors()
        log = self.generate("onnx")
        actual = self.vectors("onnx")
        session = ort.InferenceSession(str(self.onnx_path), providers=["CPUExecutionProvider"])
        for index in range(2):
            filename = f"input_{index:03d}.hex"
            self.assertEqual(integer[filename], actual[filename])
            values = reference_io.read_hex(self.directory("onnx") / filename, 8, True)
            output = session.run(["output"], {"input": values.astype(np.float32).reshape(1, 2, 2)})[0]
            # These are exact multiples of the output scale after original-graph Q/DQ/Neg.
            expected = (output / 2).astype(np.int8).reshape(-1)
            saved = reference_io.read_hex(self.directory("onnx") / f"output_{index:03d}.hex", 8, True)
            np.testing.assert_array_equal(saved, expected)
            self.assertNotEqual(integer[f"output_{index:03d}.hex"], actual[f"output_{index:03d}.hex"])
        for path in integer:
            if path.startswith("nodes/"):
                self.assertEqual(integer[path], actual[path])
        self.assertEqual(integer, self.vectors())  # ONNX generation leaves integer files intact.
        self.generate("onnx")
        self.assertEqual(actual, self.vectors("onnx"))
        self.generate("integer")
        self.assertEqual(actual, self.vectors("onnx"))
        self.assertIn("Model reference source: onnx; node references: integer", log)
        self.assertIn("Integer vs ONNX:", log)

    def test_post_flatten_conversion_is_distinct_from_fixed_point_rounding(self):
        self.generate("integer")
        self.generate("onnx")
        values = reference_io.read_hex(self.directory() / "input_000.hex", 8, True)
        integer = reference_io.read_hex(self.directory() / "output_000.hex", 8, True)
        onnx_values = reference_io.read_hex(self.directory("onnx") / "output_000.hex", 8, True)
        np.testing.assert_array_equal(integer, values)
        np.testing.assert_array_equal(onnx_values, np.rint(values / 2).astype(np.int8))
        # The conversion scale 1/2 is exactly representable at the default precision.
        # Performing the omitted operation is sufficient; a tolerance would hide it.
        corrected = requantize_reference(values, 0.5, 0, 32)
        np.testing.assert_array_equal(corrected, onnx_values)
        self.assertFalse(np.array_equal(integer, onnx_values))

        # A separate numerical case: low precision approximates 0.3 by 0.25.
        # There is no omitted operation, but the constants give different results.
        fixed = requantize_reference(np.array([5], np.int32), 0.3, 0, 2)
        exact = quantize_reference(np.array([1.5], np.float32),
                                   {"type": "int8", "scale": 1.0, "zero_point": 0})
        self.assertEqual(fixed.tolist(), [1])
        self.assertEqual(exact.tolist(), [2])

    def test_manifest_records_sources_configuration_and_identity(self):
        for source in ["integer", "onnx"]:
            self.generate(source)
            manifest = json.loads((self.directory(source) / "reference.json").read_text())
            self.assertEqual(manifest["reference_source"], source)
            self.assertEqual(manifest["node_reference_source"], "integer")
            self.assertEqual(manifest["seed"], 42)
            self.assertEqual(manifest["tests"], 2)
            self.assertEqual(manifest["precision"], self.config)
            self.assertEqual(manifest["onnx_output"], "output")
            self.assertEqual(manifest["onnxruntime_graph_optimization"], "ORT_DISABLE_ALL")
            self.assertEqual(manifest["onnx_sha256"], hashlib.sha256(self.onnx_path.read_bytes()).hexdigest())
            self.assertGreater(manifest["integer_vs_onnx"][0]["different_elements"], 0)
            self.assertEqual(manifest["schema_version"], 2)
            self.assertEqual(manifest["test_indices"], [0, 1])
            self.assertEqual(manifest["vector_sha256"], {
                name: hashlib.sha256(values).hexdigest() for name, values in self.vectors(source).items()})
            self.assertEqual(validate_references(self.model, source, 2, self.config,
                self.directory(source), self.artifacts)["status"], "provenance-validated")

    def test_reduced_generation_removes_stale_indices_and_obsolete_generated_nodes(self):
        self.generate()
        old = self.directory() / 'nodes/obsolete'
        old.mkdir()
        (old / 'input_001.hex').write_text('01\n')
        (old / 'output_001.hex').write_text('01\n')
        with contextlib.redirect_stdout(io.StringIO()):
            generator.generate_model(self.model, 1, 42, self.config)
        self.assertFalse(old.exists())
        self.assertFalse(any('_001.hex' in name for name in self.vectors()))
        self.assertEqual(validate_references(self.model, 'integer', 1, self.config,
            self.directory(), self.artifacts)['status'], 'provenance-validated')

    def test_failed_generation_cannot_leave_a_valid_manifest_or_use_legacy_escape(self):
        self.generate()
        with patch.object(generator, 'generate_node_references', side_effect=RuntimeError('injected failure')), \
             contextlib.redirect_stdout(io.StringIO()), self.assertRaisesRegex(RuntimeError, 'injected failure'):
            generator.generate_model(self.model, 2, 42, self.config)
        self.assertFalse((self.directory() / 'reference.json').exists())
        with self.assertRaisesRegex(ProvenanceError, 'generation incomplete'):
            validate_references(self.model, 'integer', 2, self.config,
                self.directory(), self.artifacts, allow_legacy=True)

    def test_generation_preserves_unrelated_files_but_preflight_rejects_foreign_hex(self):
        self.generate()
        note = self.directory() / 'input_notes.hex'
        archived = self.directory() / 'archive/input_999.hex'
        archived.parent.mkdir()
        for path in (note, archived):
            path.write_text('preserve debugging evidence\n')
        self.generate()
        for path in (note, archived):
            self.assertEqual(path.read_text(), 'preserve debugging evidence\n')
        with self.assertRaisesRegex(ProvenanceError, 'vector file set'):
            validate_references(self.model, 'integer', 2, self.config, self.directory(), self.artifacts)

    def test_nonpositive_counts_preserve_existing_references(self):
        self.generate()
        before = self.vectors()
        manifest = (self.directory() / 'reference.json').read_bytes()
        for count in (0, -1):
            with self.assertRaisesRegex(ValueError, 'positive'):
                generator.generate_model(self.model, count, 42, self.config)
        self.assertEqual(before, self.vectors())
        self.assertEqual(manifest, (self.directory() / 'reference.json').read_bytes())

    def test_final_reshape_with_batch_keeps_the_same_serialization(self):
        self.metadata["outputs"][0].update(tensor="output", shape=[1, 2, 2])
        self.metadata["quantization"]["output"] = dict(self.metadata["quantization"]["flat"])
        self.metadata["nodes"].append({"name": "Reshape", "type": "Reshape", "input": "flat",
                                       "output": "output", "shape": [1, 2, 2]})
        (self.artifacts / self.model / "model.json").write_text(json.dumps(self.metadata))
        model = onnx.load(self.onnx_path)
        model.graph.node[-1].output[0] = "dequantized"
        model.graph.node.append(helper.make_node("Reshape", ["dequantized", "shape"], ["output"]))
        model.graph.initializer.append(numpy_helper.from_array(np.array([1, 2, 2], np.int64), "shape"))
        model.graph.output[0].CopyFrom(helper.make_tensor_value_info("output", TensorProto.FLOAT, [1, 2, 2]))
        onnx.save(model, self.onnx_path)
        self.generate("integer")
        self.generate("onnx")
        integer = self.vectors()
        self.assertEqual(integer["input_000.hex"], integer["output_000.hex"])
        expected = reference_io.read_hex(self.directory("onnx") / "output_000.hex", 8, True)
        values = reference_io.read_hex(self.directory() / "input_000.hex", 8, True)
        np.testing.assert_array_equal(expected, np.rint(values / 2).astype(np.int8))

    def test_conflicting_provenance_is_rejected_before_overwriting_vectors(self):
        self.generate("onnx")
        before = self.vectors("onnx")
        manifest = self.directory("onnx") / "reference.json"
        manifest.write_text(json.dumps({"reference_source": "integer"}))
        with self.assertRaisesRegex(ValueError, "Refusing to overwrite"):
            self.generate("onnx")
        self.assertEqual(before, self.vectors("onnx"))

    def test_unknown_source_is_rejected(self):
        with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()):
            generator.parse_args(["--model", self.model, "--reference-source", "typo"])
        with self.assertRaisesRegex(ValueError, "Unknown reference source"):
            self.generate("typo")

    def test_make_propagates_source_and_seed_without_training(self):
        root = Path(__file__).resolve().parent.parent
        for source in ["integer", "onnx"]:
            result = subprocess.run(
                ["make", "-n", "reference-only", "test-model", "test-nodes",
                 f"REFERENCE_SOURCE={source}", "REFERENCE_SEED=42"],
                cwd=root, check=True, capture_output=True, text=True)
            self.assertIn(f"--reference-source {source}", result.stdout)
            self.assertIn("--seed 42", result.stdout)
            self.assertEqual(result.stdout.count(f"-DreferenceSource={source}"), 2)
            self.assertNotIn("training.train", result.stdout)


if __name__ == "__main__":
    unittest.main()
