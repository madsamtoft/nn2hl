"""Disposable SimpleTensor QAT/export/extraction and integer-oracle fixture."""
import contextlib
import io
import json
from pathlib import Path
import sys

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import numpy as np
import onnx
import torch

from extract.graph import get_producer_map, resolve_quantized_source
from extract.pipeline import extract_model
from training.export import save_artifacts
from training.models.simple_tensor import SimpleTensor
from training.quantization import prepare_qat
from verification.reference.graph import generate_node_references
from verification.reference.io import read_hex


def generate(destination):
    destination = Path(destination)
    destination.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(1)
    with torch.random.fork_rng(), contextlib.redirect_stdout(io.StringIO()):
        torch.manual_seed(7)
        example = torch.linspace(-1, 1, 784).reshape(1, 1, 28, 28)
        original = SimpleTensor()
        with torch.no_grad():
            original.weight.copy_(((torch.arange(7840).reshape(784, 10) * 17 +
                                    torch.arange(784).reshape(-1, 1) * 3) % 23 - 11) / 32)
        network = prepare_qat(original, example)
        assert list(dict(network.named_parameters())) == ["weight"]
        # One real QAT optimizer step, without downloading data or retraining artifacts.
        before = network.weight.detach().clone()
        optimizer = torch.optim.SGD(network.parameters(), lr=0.001)
        loss = (network(example) - torch.linspace(-.2, .3, 10)).square().mean()
        loss.backward()
        optimizer.step()
        optimizer.zero_grad()
        assert not torch.equal(before, network.weight)
        save_artifacts(network, example, destination, "simple_tensor")
        path = destination / "simple_tensor_int8.onnx"
        graph = onnx.load(path)
        onnx.checker.check_model(graph)
        matmul, = [n for n in graph.graph.node if n.op_type == "MatMul"]
        assert matmul.name == "/MatMul"
        producers = get_producer_map(graph)
        assert producers[matmul.input[1]].op_type == "DequantizeLinear"
        assert resolve_quantized_source(matmul.input[1], producers) == ("weight", "weight")
        assert any(n.op_type == "QuantizeLinear" and n.input[0] == matmul.output[0]
                   for n in graph.graph.node)
        directory = destination / "simple_tensor_int8"
        description = extract_model(path, directory)
        assert [n["type"] for n in description["nodes"]] == ["Flatten", "Linear"]
        linear = description["nodes"][1]
        assert linear["weight"]["shape"] == [10, 784]
        assert linear["attributes"] == {"alpha": 1., "beta": 1., "transB": 1}
        parameters = {name: read_hex(directory / p["file"], p["bits"], p["signed"]).reshape(p["shape"])
                      for name, p in description["parameters"].items()}
        q = description["quantization"]["weight"]
        onnx_weight = onnx.numpy_helper.to_array(next(i for i in graph.graph.initializer if i.name == "weight"))
        weight_if_of = np.clip(np.round(onnx_weight.astype(np.float64) / q["scale"]) + q["zero_point"],
                               -128, 127).astype(np.int64)
        np.testing.assert_array_equal(parameters[linear["weight"]["name"]], weight_if_of.T)
        assert linear["weight"]["scale"] == q["scale"]
        assert linear["weight"]["zero_point"] == q["zero_point"]
        assert not parameters[linear["bias"]["name"]].any()
        cases = []
        for index, positions in enumerate(([0, 17, 783], [1, 392, 781])):
            values = np.zeros(784, dtype=np.int8)
            values[list(positions)] = [13, -7, 3]
            expected_accumulator = values.astype(np.int64) @ weight_if_of
            # The common reshape-without-transpose bug must give a different answer.
            assert not np.array_equal(expected_accumulator,
                                      weight_if_of.reshape(10, 784) @ values.astype(np.int64))
            tensors = generate_node_references(description, parameters,
                {"input": values.reshape(1, 1, 28, 28)}, destination / "references", index,
                {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24})
            np.testing.assert_array_equal(tensors["/MatMul_accumulator"], expected_accumulator)
            expected = tensors[description["outputs"][0]["tensor"]].reshape(-1)
            assert len(set(expected.tolist())) >= 3
            cases.append({"input": values.tolist(), "expected": expected.tolist(),
                          "accumulator": expected_accumulator.tolist()})
        result = {"model": str(directory / "model.json"), "cases": cases}
        (destination / "fixture.json").write_text(json.dumps(result, indent=2) + "\n")
        return result


if __name__ == "__main__":
    print(json.dumps(generate(sys.argv[1])))
