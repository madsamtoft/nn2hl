"""Host image quantization must also support image-shaped model outputs."""

import json
from pathlib import Path
import tempfile
import unittest

import numpy as np
import onnx
from onnx import helper, TensorProto

from demonstration.quantize_hex import quantize_pixels
from demonstration.requantize_hex import requantize_output


class DemoQuantizationTest(unittest.TestCase):
    def test_requantize_signed_output_uses_output_scale_and_clips(self):
        metadata = {
            "inputs": [{"name": "x"}],
            "outputs": [{"tensor": "y", "shape": [1, 6]}],
            "quantization": {
                "x": {"type": "int8", "scale": 1 / 128, "zero_point": 0},
                "y": {"type": "int8", "scale": 0.25, "zero_point": -2},
            },
        }
        data = bytes.fromhex("80 FE FF 01 02 7F")
        self.assertEqual(requantize_output(data, metadata), bytes([0, 0, 64, 191, 255, 255]))
        with self.assertRaisesRegex(ValueError, "Expected 6 output bytes"):
            requantize_output(data + bytes(8), metadata)

    def test_denoising_preserves_supplied_pixels_and_checks_metadata(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            model = "denoising_cnn_int8"
            (root / model).mkdir()
            shape = [1, 1, 28, 28]
            graph = helper.make_graph(
                [helper.make_node("QuantizeLinear", ["x", "scale", "zero"], ["y"])],
                "image",
                [helper.make_tensor_value_info("x", TensorProto.FLOAT, shape)],
                [helper.make_tensor_value_info("y", TensorProto.INT8, shape)],
                [helper.make_tensor("scale", TensorProto.FLOAT, [], [1 / 128]),
                 helper.make_tensor("zero", TensorProto.INT8, [], [-20])],
            )
            onnx.save(helper.make_model(graph), root / f"{model}.onnx")
            quant = {"type": "int8", "scale": 1 / 128, "zero_point": -20}
            metadata = {
                "inputs": [{"name": "x", "type": "TensorProto.FLOAT", "shape": shape}],
                "outputs": [{"tensor": "y", "shape": shape}],
                "quantization": {"x": quant, "y": quant},
            }
            path = root / model / "model.json"
            path.write_text(json.dumps(metadata))
            pixels = np.arange(784).astype(np.uint8)
            expected = (np.rint(pixels.astype(np.float32) / 255 * 128) - 20).astype(np.int8)
            self.assertEqual(quantize_pixels(pixels.tobytes(), model, root), expected.tobytes())
            with self.assertRaisesRegex(ValueError, "784 pixel bytes"):
                quantize_pixels(b"\x00", model, root)
            quant["scale"] = 1 / 64
            path.write_text(json.dumps(metadata))
            with self.assertRaisesRegex(ValueError, "quantization differs"):
                quantize_pixels(pixels.tobytes(), model, root)
