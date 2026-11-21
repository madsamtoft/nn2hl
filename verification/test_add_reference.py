import tempfile
from pathlib import Path
import unittest

import numpy as np
from reference.graph import generate_node_references
from reference.operators import add_reference


class AddReferenceTest(unittest.TestCase):
    def spec(self, tensor, scale=1.0, zero=0):
        return dict(tensor=tensor, type="int8", bits=8, signed=True, scale=scale, zero_point=zero)

    def node(self, activation=None):
        return dict(name="add", type="Add", inputs=[self.spec("left", .5, 3), self.spec("right", 1.5, -2)],
                    output=self.spec("sum", 1.0, -5), activation=activation)

    def test_center_scale_round_once_and_saturate(self):
        # Signed half ties, unequal scales, nonzero zero points, and both saturation bounds.
        left = np.array([4, 6, 2, 0, 6, 127, -128], np.int8)
        right = np.array([-2, -2, -2, -2, -1, 127, -128], np.int8)
        node = {"source": self.node()}
        result = add_reference(left, right, node, {"requantize_fractional_bits": 32})
        np.testing.assert_array_equal(result, [-5, -3, -5, -7, -2, 127, -128])
        node["source"]["activation"] = "relu"
        np.testing.assert_array_equal(add_reference(left, right, node, {"requantize_fractional_bits": 32}),
                                      [-5, -3, -5, -5, -2, 127, -5])

    def test_graph_resolves_both_named_operands_and_fuses_activation(self):
        # Reverse source order to exercise dependency resolution, not sequential value reuse.
        source = self.node("relu")
        model = {"inputs": [{"name": "input"}], "nodes": [source,
            dict(name="left", type="ReLU", input="input", output="left"),
            dict(name="right", type="ReLU", input="left", output="right")]}
        with tempfile.TemporaryDirectory() as directory:
            result = generate_node_references(model, {}, {"input": np.array([[4, 6]], np.int8)},
                                              Path(directory), 0, {"requantize_fractional_bits": 32})
            np.testing.assert_array_equal(result["sum"], [5, 9])
            self.assertEqual(result["sum"].dtype, np.int8)
            self.assertTrue((Path(directory) / "nodes/add/output_000.hex").is_file())

    def test_rejects_broadcasting_and_unsupported_activation(self):
        node = {"source": self.node()}
        with self.assertRaisesRegex(ValueError, "equal shapes"):
            add_reference(np.zeros(2), np.zeros(1), node, {"requantize_fractional_bits": 32})
        node["source"]["activation"] = "sigmoid"
        with self.assertRaisesRegex(ValueError, "Unsupported Add activation"):
            add_reference(np.zeros(2), np.zeros(2), node, {"requantize_fractional_bits": 32})
