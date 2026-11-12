import operator
from pathlib import Path
import tempfile
import unittest

import numpy as np
import onnx
import torch
from torch.ao.quantization import FakeQuantize

from ci.generate_models import Graph
from extract.pipeline import extract_model
from simple_tensor_fixture import SimpleTensor, generate
from training.quantization import prepare_qat
from verification.reference.io import read_hex


class ConstantMatMulTest(unittest.TestCase):
    def test_prepared_weight_and_output_fake_quantization(self):
        prepared = prepare_qat(SimpleTensor(), torch.zeros(1, 1, 28, 28))
        matmul, = [n for n in prepared.graph.nodes if n.target is operator.matmul]
        weight_quant = matmul.args[1]
        self.assertEqual(weight_quant.op, "call_module")
        self.assertIsInstance(prepared.get_submodule(weight_quant.target), FakeQuantize)
        self.assertEqual(weight_quant.args[0].target, "weight")
        output_quant, = matmul.users
        self.assertIsInstance(prepared.get_submodule(output_quant.target), FakeQuantize)
        self.assertEqual(list(dict(prepared.named_parameters())), ["weight"])

    def test_simple_tensor_qat_export_and_native_matmul_extraction(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = generate(tmp)
            self.assertEqual(len(result["cases"]), 2)

    def test_runtime_rhs_is_retained_and_non_matrix_constant_is_rejected(self):
        for runtime in (True, False):
            with self.subTest(runtime=runtime), tempfile.TemporaryDirectory() as tmp:
                graph = Graph([1, 3])
                weight = graph.constant("weight", np.ones((3, 2) if runtime else (1, 3, 2)), np.float32)
                rhs = graph.qdq(weight, "weight_format", 1.)
                graph.op("MatMul", "multiply", rhs)
                graph.quantize("output_format", 1.)
                path = Path(tmp) / "model.onnx"
                graph.save(path, [1, 2] if runtime else [1, 1, 2])
                if runtime:
                    model = onnx.load(path)
                    initializer = next(i for i in model.graph.initializer if i.name == "weight")
                    model.graph.initializer.remove(initializer)
                    model.graph.input.append(onnx.helper.make_tensor_value_info("weight", onnx.TensorProto.FLOAT, [3, 2]))
                    onnx.save(model, path)
                    description = extract_model(path, Path(tmp) / "extracted")
                    multiply, = description["nodes"]
                    self.assertEqual([x["tensor"] for x in multiply["inputs"]], ["input", "weight"])
                    self.assertNotIn("weight", multiply)
                    self.assertEqual(description["parameters"], {})
                else:
                    with self.assertRaisesRegex(ValueError, "rank-2"):
                        extract_model(path, Path(tmp) / "extracted")

    def test_conv_gemm_weights_and_bias_remain_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            graph = Graph([1, 1, 3, 3])
            conv_weight = np.array([[[[1., -2.], [3., 0.]]]])
            linear_weight = np.array([[1., 2., -3., 4.], [-4., 3., 2., -1.]])
            graph.layer("Conv", "conv", conv_weight, [2.], kernel_shape=[2, 2])
            graph.op("Flatten", "flatten", axis=1)
            graph.quantize("flat_format", 1.)
            graph.layer("Gemm", "linear", linear_weight, [-1., 3.])
            path = root / "regression.onnx"
            graph.save(path, [1, 2])
            description = extract_model(path, root / "extracted")
            self.assertEqual([n["type"] for n in description["nodes"]], ["Conv", "Flatten", "Linear"])
            for name, expected in (("conv_weight", conv_weight), ("linear_weight", linear_weight),
                                   ("conv_bias", np.array([2.])), ("linear_bias", np.array([-1., 3.]))):
                p = description["parameters"][name]
                actual = read_hex(root / "extracted" / p["file"], p["bits"], p["signed"]).reshape(p["shape"])
                np.testing.assert_array_equal(actual, expected)

    def test_matmul_relu_and_gemm_can_share_initializer_without_layout_mutation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            graph = Graph([1, 3])
            original = np.array([[1., -2.], [3., 4.], [-5., 6.]])
            weight = graph.constant("shared_weight", original, np.float32)
            rhs = graph.qdq(weight, "weight_format", .5)
            graph.op("MatMul", "multiply", rhs)
            graph.op("Relu", "relu")
            graph.quantize("multiply_format", 1.)
            bias = graph.constant("bias", np.zeros(3), np.float32)
            graph.op("Gemm", "gemm", rhs, bias, alpha=1., beta=1., transB=1)
            graph.quantize("output_format", 1.)
            path = root / "shared.onnx"
            graph.save(path, [1, 3])
            description = extract_model(path, root / "extracted")
            matmul, gemm = description["nodes"]
            self.assertEqual([matmul["type"], gemm["type"]], ["MatMul", "Linear"])
            self.assertEqual(matmul["activation"], "relu")
            self.assertEqual(matmul["weight"]["name"], "shared_weight")
            self.assertNotIn("bias", matmul)
            self.assertEqual(matmul["attributes"], {})
            self.assertEqual(gemm["weight"]["name"], "shared_weight")
            for node, expected in ((matmul, original * 2), (gemm, original * 2)):
                p = node["weight"]
                actual = read_hex(root / "extracted" / p["file"], p["bits"], p["signed"]).reshape(p["shape"])
                np.testing.assert_array_equal(actual, expected)
                self.assertEqual(p["scale"], .5)
                self.assertEqual(p["zero_point"], 0)


if __name__ == "__main__":
    unittest.main()
