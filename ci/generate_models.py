"""Provision synthetic Q/DQ ONNX models through the real extractor, without training."""
import argparse
from pathlib import Path
import shutil
import subprocess
import sys

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

from extract.pipeline import extract_model


class Graph:
    def __init__(self, shape, scale=1.0):
        self.shape = shape
        self.nodes = []
        self.constants = []
        self.current = self.qdq("input", "input_format", scale)

    def constant(self, name, value, dtype):
        self.constants.append(numpy_helper.from_array(np.array(value, dtype=dtype), name))
        return name

    def qdq(self, value, name, scale, zero=0):
        s = self.constant(name + "_scale", scale, np.float32)
        z = self.constant(name + "_zero", zero, np.int8)
        self.nodes.extend([
            helper.make_node("QuantizeLinear", [value, s, z], [name + "_q"], name=name + "_quantize"),
            helper.make_node("DequantizeLinear", [name + "_q", s, z], [name + "_dq"], name=name + "_dequantize"),
        ])
        return name + "_dq"

    def op(self, kind, name, *extra, **attributes):
        self.nodes.append(helper.make_node(kind, [self.current, *extra], [name], name=name, **attributes))
        self.current = name

    def quantize(self, name, scale, zero=0):
        self.current = self.qdq(self.current, name, scale, zero)

    def layer(self, kind, name, weights, bias, output_scale=1.0, relu=False, **attributes):
        defaults = ({"strides": [1, 1], "pads": [0, 0, 0, 0], "dilations": [1, 1], "group": 1}
                    if kind == "Conv" else {"alpha": 1.0, "beta": 1.0, "transB": 1})
        attributes = {**defaults, **attributes}
        w = self.constant(name + "_weight", weights, np.float32)
        w = self.qdq(w, name + "_weight_format", 1.0)
        b = self.constant(name + "_bias", bias, np.float32)
        self.op(kind, name, w, b, **attributes)
        if relu:
            self.op("Relu", name + "_activation")
        self.quantize(name + "_output", output_scale)

    def save(self, path, output_shape):
        self.nodes.append(helper.make_node("Identity", [self.current], ["output"], name="output_alias"))
        graph = helper.make_graph(self.nodes, path.stem,
            [helper.make_tensor_value_info("input", TensorProto.FLOAT, self.shape)],
            [helper.make_tensor_value_info("output", TensorProto.FLOAT, output_shape)], self.constants)
        model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], ir_version=8)
        onnx.checker.check_model(model)
        path.parent.mkdir(parents=True, exist_ok=True)
        onnx.save(model, path)


def fixtures(root):
    # These shapes and coefficients are contracts asserted by existing Scala suites.
    models = []
    g = Graph([1, 1, 4, 4])
    g.layer("Conv", "conv", [[[[1, 0], [0, 1]]]], [1], kernel_shape=[2, 2])
    models.append(("tiny_conv_int8", g, [1, 1, 3, 3]))
    g = Graph([1, 1, 4, 4])
    g.layer("Conv", "conv", np.array([np.ones((1, 2, 2)), np.full((1, 2, 2), 2)]), [0, 0], kernel_shape=[2, 2])
    models.append(("channel_address_int8", g, [1, 2, 3, 3]))
    g = Graph([1, 1, 4, 5])
    g.layer("Conv", "first", np.ones((2, 1, 2, 2)), [1, -1], kernel_shape=[2, 2])
    g.layer("Conv", "second", np.ones((1, 2, 3, 3)), [0], kernel_shape=[3, 3], strides=[2, 2], pads=[1, 1, 1, 1])
    models.append(("shared_conv_int8", g, [1, 1, 2, 2]))
    g = Graph([1, 1, 28, 28])
    g.layer("Conv", "conv", np.ones((1, 1, 3, 3)), [0], relu=True, kernel_shape=[3, 3])
    g.op("Flatten", "flat", axis=1)
    g.quantize("flat_format", 1.0)
    weights = np.zeros((10, 26 * 26)); weights[:, :10] = np.eye(10)
    g.layer("Gemm", "linear", weights, np.zeros(10), transB=1)
    models.append(("simple_mnist_int8", g, [1, 10]))
    for name, graph, shape in models:
        work = root / "build/ci-fixtures" / name
        graph.save(work.with_suffix(".onnx"), shape)
        extract_model(work.with_suffix(".onnx"), work)
        destination = root / "src/test/resources/models" / name
        shutil.copytree(work, destination, dirs_exist_ok=True)


def models(root):
    # A small chain exercises extraction, stored Conv/Linear, pooling, shape
    # stages, changed Q/DQ formats, Tanh and Softmax. Dyadic scales avoid bias
    # approximation and reciprocal-scale differences in the exact ONNX case.
    g = Graph([1, 1, 4, 4], 1 / 128)
    g.layer("Conv", "conv", [[[[1, 0], [0, -1]]]], [0], .25, relu=True, kernel_shape=[2, 2])
    g.op("MaxPool", "pool", kernel_shape=[2, 2], strides=[1, 1])
    g.quantize("pool_format", .25)
    g.op("Flatten", "flat", axis=1)
    g.quantize("transition", .5)
    shape = g.constant("shape", [1, 4], np.int64)
    g.op("Reshape", "reshape", shape)
    g.quantize("reshape_format", .5)
    g.layer("Gemm", "linear", [[1, -1, 0, 0], [0, 1, -1, 0], [0, 0, 1, -1]], [-.5, 0, .5], .5, transB=1)
    g.op("Tanh", "tanh")
    g.quantize("tanh_output", 1 / 128)
    g.op("Softmax", "softmax", axis=1)
    g.quantize("probabilities", 1 / 128)
    yield "ci_chain_int8", g, [1, 3]
    # Keep the known reciprocal approximation visible, separate from exact
    # hardware-versus-integer verification. ci/check_references.py checks every
    # expected output element, never a blanket tolerance or expected test failure.
    g = Graph([1, 10], 1 / 32)
    g.op("Softmax", "softmax", axis=1)
    g.quantize("probabilities", 0.007843113504350185)
    yield "ci_softmax_int8", g, [1, 10]


def generate(root, references=True):
    fixtures(root)
    for name, graph, shape in models(root):
        path = root / "artifacts" / (name + ".onnx")
        graph.save(path, shape)
        extract_model(path, path.with_suffix(""))
        if references:
            for source in ("integer", "onnx"):
                subprocess.run([sys.executable, "verification/generate_reference.py", "--model", name,
                    "--tests", "2", "--seed", "42", "--reference-source", source,
                    "--requantize-fractional-bits", "32", "--softmax-fractional-bits", "24"], cwd=root, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixtures-only", action="store_true")
    args = parser.parse_args()
    generate(Path.cwd(), references=not args.fixtures_only)
