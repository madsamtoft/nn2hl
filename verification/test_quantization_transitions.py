import contextlib
import io
from pathlib import Path
import tempfile
import unittest

import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper

from extract.pipeline import extract_model
from reference.graph import generate_node_references
from reference.onnx_reference import create_model_session
from reference.operators import softmax_reference


class QuantizationTransitionTest(unittest.TestCase):
    def check_chain(self, scales, zero_points=None):
        zero_points = zero_points or [0] * len(scales)
        initializers = []
        nodes = []
        value = "input"
        shape = [1, 16, 16]
        for index, (scale, zero) in enumerate(zip(scales, zero_points)):
            initializers.extend([
                numpy_helper.from_array(np.array(scale, np.float32), f"scale{index}"),
                numpy_helper.from_array(np.array(zero, np.int8), f"zero{index}"),
            ])
            nodes.extend([
                helper.make_node("QuantizeLinear", [value, f"scale{index}", f"zero{index}"],
                                 [f"q{index}"], name=f"quantize{index}"),
                helper.make_node("DequantizeLinear", [f"q{index}", f"scale{index}", f"zero{index}"],
                                 [f"dq{index}"]),
            ])
            value = f"dq{index}"
            if index < len(scales) - 1:
                # Exercise transitions both before and after shape-only operations.
                if index % 2 == 0:
                    nodes.append(helper.make_node("Flatten", [value], [f"shape{index}"],
                                                  name=f"flatten{index}", axis=1))
                    shape = [1, 256]
                else:
                    initializers.append(numpy_helper.from_array(np.array([1, 16, 16], np.int64), f"target{index}"))
                    nodes.append(helper.make_node("Reshape", [value, f"target{index}"],
                                                  [f"shape{index}"], name=f"reshape{index}"))
                    shape = [1, 16, 16]
                value = f"shape{index}"
        nodes.append(helper.make_node("Identity", [value], ["output"]))
        graph = helper.make_graph(nodes, "transitions",
            [helper.make_tensor_value_info("input", TensorProto.FLOAT, [1, 16, 16])],
            [helper.make_tensor_value_info("output", TensorProto.FLOAT, shape)], initializer=initializers)
        model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], ir_version=8)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "transitions.onnx"
            onnx.save(model, path)
            with contextlib.redirect_stdout(io.StringIO()):
                description = extract_model(path, root / "extracted")
            transitions = [n for n in description["nodes"] if n["type"] == "Requantize"]
            expected_count = sum((a, za) != (b, zb) for a, b, za, zb in
                                 zip(scales, scales[1:], zero_points, zero_points[1:]))
            self.assertEqual(len(transitions), expected_count)
            values = np.arange(-128, 128, dtype=np.int16).astype(np.int8).reshape(1, 16, 16)
            references = generate_node_references(description, {}, {"input": values}, root / "vectors", 0,
                {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24})
            actual = references[description["outputs"][0]["tensor"]].reshape(-1)
            # Read the final original QuantizeLinear result directly, independently
            # of extracted metadata, reference handlers and output re-quantization.
            model.graph.output.append(helper.make_tensor_value_info(f"q{len(scales)-1}", TensorProto.INT8, shape))
            session = ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])
            x = (values.astype(np.float32) - zero_points[0]) * scales[0]
            expected = session.run([f"q{len(scales)-1}"], {"input": x})[0].reshape(-1)
            np.testing.assert_array_equal(actual, expected)
            return description

    def test_equal_formats_do_not_add_a_stage(self):
        self.check_chain([1.0, 1.0, 1.0])

    def test_signed_rounding_boundaries_after_flatten(self):
        self.check_chain([1.0, 2.0])

    def test_saturation_and_nonzero_zero_points(self):
        self.check_chain([1.0, 0.5, 2.0], [6, -3, 7])

    def test_multiple_conversions_preserve_intermediate_rounding(self):
        self.check_chain([1.0, 2.0, 1.0, 0.5])

    def test_non_binary_scale_ratio(self):
        self.check_chain([1.0, 3.0, 2.0])

    def test_semantic_oracle_preserves_softmax_quantization_scale(self):
        # A nonintegral reciprocal scale must not be replaced by its floor.
        logits = np.array([[-41, -27, -27, -32, -22, -33, -37, -29, -35, -43]], np.int8)
        input_scale = np.float32(0.5002742409706116)
        output_scale = np.float32(0.007843113504350185)
        graph = helper.make_graph([
            helper.make_node("DequantizeLinear", ["input", "in_scale", "zero"], ["float"]),
            helper.make_node("Softmax", ["float"], ["probability"], axis=-1),
            helper.make_node("QuantizeLinear", ["probability", "out_scale", "zero"], ["output"]),
        ], "softmax_quantization", [helper.make_tensor_value_info("input", TensorProto.INT8, [1, 10])],
            [helper.make_tensor_value_info("output", TensorProto.INT8, [1, 10])], initializer=[
                numpy_helper.from_array(np.array(input_scale), "in_scale"),
                numpy_helper.from_array(np.array(output_scale), "out_scale"),
                numpy_helper.from_array(np.array(0, np.int8), "zero"),
            ])
        model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], ir_version=8)
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "softmax.onnx"
            onnx.save(model, path)
            session = create_model_session(path)
            actual = session.run(None, {"input": logits})[0]
            probabilities = np.exp((logits.astype(np.float64) - logits.max()) * float(input_scale))
            probabilities /= probabilities.sum()
            expected = np.rint(probabilities / float(output_scale)).astype(np.int8)
            np.testing.assert_array_equal(actual, expected)

    def test_existing_softmax_reciprocal_approximation_is_not_a_tolerance(self):
        values = np.array([-36, -28, -33, -43, -23, -24, -31, -39, -36, -39], np.int8)
        source = {"input": {"scale": 0.5002742409706116},
                  "output": {"scale": 0.007843113504350185, "zero_point": 0, "bits": 8},
                  "attributes": {"axis": -1}}
        actual = softmax_reference(values, {"source": source}, {}, {"softmax_fractional_bits": 24})
        probabilities = np.exp((values.astype(np.float64) - values.max()) * source["input"]["scale"])
        probabilities /= probabilities.sum()
        exact = np.rint(probabilities / source["output"]["scale"]).astype(np.int8)
        rounded_levels = np.rint(probabilities * round(1 / source["output"]["scale"])).astype(np.int8)
        np.testing.assert_array_equal(actual, rounded_levels)
        self.assertEqual(np.count_nonzero(actual.astype(int) - exact.astype(int)), 2)
        self.assertEqual(np.abs(actual.astype(int) - exact.astype(int)).max(), 1)


if __name__ == "__main__":
    unittest.main()
