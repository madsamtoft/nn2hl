"""Generate MNIST accuracy samples for manual UART inference, outside reference fixtures.

Run from the repository root: python3 -B -m scripts.generate_digits --help
"""

import argparse
import json
from pathlib import Path
import sys
import tempfile

# Support both the original direct script and repository-root module invocation.
if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import numpy as np
import onnx
import torch
from torch.ao.quantization import FakeQuantize, disable_observer
from torchvision.datasets import MNIST

from extract.graph import extract_inputs, extract_outputs
from extract.quantization import extract_quantization
from training.datasets import mnist_transform
from training.models import get_model
from training.quantization import prepare_qat
from verification.reference.graph import generate_node_references
from verification.reference.io import get_quantization, read_hex, write_hex
from verification.reference.onnx_reference import (
    create_model_session, dequantize, quantize_reference,
)
from verification.reference.provenance import sha256

ROOT = Path(__file__).resolve().parent.parent
MODELS = ("simple_mnist_int8", "mnist_int8", "mlp_int8")
PRECISION = {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24}


def preprocess_image(image):
    if image.mode != "L" or image.size != (28, 28):
        raise ValueError("Expected an original 28x28 grayscale (L) MNIST image")
    return mnist_transform()(image).unsqueeze(0).numpy()


def load_artifacts(model, artifacts):
    if model not in MODELS:
        raise ValueError(f"Cannot determine MNIST classifier preprocessing for {model!r}")
    model_path = artifacts / model / "model.json"
    onnx_path = artifacts / f"{model}.onnx"
    metadata = json.loads(model_path.read_text())
    graph = onnx.load(onnx_path)
    inputs, outputs = extract_inputs(graph), extract_outputs(graph)
    if (len(inputs) != 1 or len(outputs) != 1 or
            len(metadata["inputs"]) != 1 or len(metadata["outputs"]) != 1):
        raise ValueError("Expected one model input and output")
    if inputs != metadata["inputs"]:
        raise ValueError("ONNX inputs differ from extracted model metadata")
    if inputs[0]["shape"] != [1, 1, 28, 28]:
        raise ValueError("Expected batch=1 NCHW [1, 1, 28, 28] input (784 elements)")
    if inputs[0]["type"] != "TensorProto.FLOAT":
        raise ValueError("Expected float32 ONNX input from the MNIST training pipeline")
    if outputs[0]["shape"] != [1, 10] or any(
            outputs[0][key] != metadata["outputs"][0][key] for key in outputs[0]):
        raise ValueError("Expected matching ONNX/extracted [1, 10] classification output")
    input_quant, output_quant = get_quantization(metadata)
    if input_quant["type"] != "int8" or output_quant["type"] != "int8":
        raise ValueError("UART requires signed INT8 model input and output")
    for quant in (input_quant, output_quant):
        if (not np.isfinite(quant["scale"]) or quant["scale"] <= 0 or
                type(quant["zero_point"]) is not int or not -128 <= quant["zero_point"] <= 127):
            raise ValueError("Expected a positive finite scale and INT8 zero point")
    if extract_quantization(graph).get(inputs[0]["name"]) != input_quant:
        raise ValueError("ONNX input quantization differs from extracted model metadata")
    parameters = {
        name: read_hex(artifacts / model / info["file"], info["bits"], info["signed"]).reshape(info["shape"])
        for name, info in metadata["parameters"].items()
    }
    return metadata, parameters, create_model_session(onnx_path)


def load_pytorch(model, artifacts, input_quant):
    network = prepare_qat(get_model(model.removesuffix("_int8")), torch.zeros(1, 1, 28, 28))
    network.load_state_dict(torch.load(artifacts / f"{model.removesuffix('_int8')}_qat.pt",
                                       map_location="cpu", weights_only=True), strict=True)
    network.eval()
    network.apply(disable_observer)
    placeholder = next(node for node in network.graph.nodes if node.op == "placeholder")
    users = list(placeholder.users)
    if len(users) != 1 or users[0].op != "call_module":
        raise ValueError("Cannot identify the PyTorch input fake quantizer")
    quantizer = network.get_submodule(users[0].target)
    if (not isinstance(quantizer, FakeQuantize) or
            quantizer.scale.item() != input_quant["scale"] or
            quantizer.zero_point.item() != input_quant["zero_point"] or
            quantizer.quant_min != -128 or quantizer.quant_max != 127 or
            not quantizer.fake_quant_enabled.item()):
        raise ValueError("PyTorch checkpoint input quantization differs from selected artifacts")
    return network, quantizer


def compare(actual, expected):
    if actual.shape != expected.shape:
        raise ValueError(f"Output shapes differ: {actual.shape} vs {expected.shape}")
    difference = actual.astype(np.int64) - expected.astype(np.int64)
    return {"different_elements": int(np.count_nonzero(difference)),
            "max_absolute_difference": int(np.abs(difference).max())}


def prediction(values, label):
    digit = int(values.reshape(-1).argmax())
    return {"digit": digit, "matches_label": digit == label}


def generate_uart_tests(output, digits, *, model, artifacts=ROOT / "artifacts",
                        data_dir=ROOT / "data", download=False, sample_index=None,
                        pytorch=False, precision=None):
    artifacts, output = Path(artifacts).resolve(), Path(output).resolve()
    # Manual samples must never replace permanent references, models or datasets.
    for protected in (ROOT / "verification" / "vectors", artifacts, Path(data_dir).resolve()):
        if output == protected or output.is_relative_to(protected):
            raise ValueError(f"Manual output must be outside {protected}")
    if output.exists():
        raise FileExistsError(f"Use a new output directory to preserve existing samples: {output}")
    if not digits or any(type(digit) is not int or digit not in range(10) for digit in digits):
        raise ValueError("Choose MNIST digits 0 through 9")
    if sample_index is not None and (len(digits) != 1 or sample_index < 0):
        raise ValueError("A nonnegative sample index requires exactly one digit")
    config = dict(PRECISION if precision is None else precision)
    if any(type(config[key]) is not int or config[key] <= 0 for key in PRECISION):
        raise ValueError("Reference fractional bit counts must be positive integers")
    metadata, parameters, session = load_artifacts(model, artifacts)
    input_quant, output_quant = get_quantization(metadata)
    network, torch_input_quantizer = load_pytorch(model, artifacts, input_quant) if pytorch else (None, None)
    dataset = MNIST(root=data_dir, train=False, download=download)
    selected = []
    for digit in digits:
        matches = (dataset.targets == digit).nonzero().flatten()
        if not len(matches):
            raise ValueError(f"No MNIST test sample with label {digit}")
        index = int(matches[0]) if sample_index is None else sample_index
        if index >= len(dataset) or int(dataset.targets[index]) != digit:
            raise ValueError(f"Test sample {index} does not have requested label {digit}")
        selected.append((digit, index))

    output.mkdir(parents=True, exist_ok=False)
    reports = []
    with tempfile.TemporaryDirectory(prefix="mnist-uart-nodes-") as scratch:
        for digit, index in selected:
            image, label = dataset[index]
            float_input = preprocess_image(image)
            hardware_input = quantize_reference(float_input, input_quant)
            if hardware_input.shape != tuple(metadata["inputs"][0]["shape"]) or hardware_input.size != 784:
                raise ValueError("Quantized MNIST input must contain exactly 784 elements")
            # Replay exactly the same logical input as generate_reference.py.
            replay_input = dequantize(hardware_input, input_quant["scale"], input_quant["zero_point"])
            if not np.array_equal(quantize_reference(replay_input, input_quant), hardware_input):
                raise ValueError("Hardware input does not survive ONNX Q/DQ replay exactly")
            onnx_input, onnx_output = session.get_inputs()[0].name, session.get_outputs()[0].name
            onnx_values = session.run([onnx_output], {onnx_input: float_input})[0]
            onnx_quantized = quantize_reference(onnx_values, output_quant)
            replay_values = session.run([onnx_output], {onnx_input: replay_input})[0]
            replay_quantized = quantize_reference(replay_values, output_quant)
            if not np.array_equal(onnx_quantized, replay_quantized):
                raise ValueError("ONNX outputs differ for original and hardware-replayed inputs")
            values = generate_node_references(metadata, parameters,
                {metadata["inputs"][0]["name"]: hardware_input}, Path(scratch), 0, config)
            integer_output = values[metadata["outputs"][0]["tensor"]].reshape(1, 10)
            if integer_output.dtype != np.int8:
                raise ValueError("Integer reference output must be INT8")

            image.save(output / f"{digit}.png")
            np.save(output / f"{digit}.input-float.npy", float_input)
            raw = np.asarray(image, dtype=np.uint8)
            write_hex(output / f"{digit}.raw-u8.hex", raw)
            (output / f"{digit}.raw-u8.bin").write_bytes(raw.tobytes(order="C"))
            write_hex(output / f"{digit}.quantized-i8.hex", hardware_input)
            (output / f"{digit}.quantized-i8.bin").write_bytes(hardware_input.tobytes(order="C"))
            write_hex(output / f"{digit}.hex", hardware_input)
            (output / f"{digit}.bin").write_bytes(hardware_input.tobytes(order="C"))
            write_hex(output / f"{digit}.expected.hex", integer_output)
            write_hex(output / f"{digit}.onnx.hex", onnx_quantized)
            np.save(output / f"{digit}.onnx.npy", onnx_values)
            report = {
                "label": int(label), "test_index": index,
                "onnx_output_int8": onnx_quantized.reshape(-1).tolist(),
                "integer_output_int8": integer_output.reshape(-1).tolist(),
                "onnx_prediction": prediction(onnx_values, label),
                "integer_prediction": prediction(integer_output, label),
                "integer_vs_onnx": compare(integer_output, onnx_quantized),
                "onnx_original_vs_replay": compare(onnx_quantized, replay_quantized),
            }
            if network is not None:
                torch_inputs = []
                hook = torch_input_quantizer.register_forward_hook(
                    lambda module, args, result: torch_inputs.append(result.detach().numpy()))
                try:
                    with torch.inference_mode():
                        torch_values = network(torch.from_numpy(float_input)).numpy()
                finally:
                    hook.remove()
                torch_input = quantize_reference(torch_inputs[0], input_quant)
                torch_quantized = quantize_reference(torch_values, output_quant)
                np.save(output / f"{digit}.pytorch.npy", torch_values)
                write_hex(output / f"{digit}.pytorch-input.hex", torch_input)
                report.update(pytorch_prediction=prediction(torch_values, label),
                    pytorch_input_vs_onnx_int8=compare(torch_input, hardware_input),
                    pytorch_vs_onnx_int8=compare(torch_quantized, onnx_quantized),
                    pytorch_vs_onnx_float_max_abs=float(np.abs(torch_values - onnx_values).max()))
                if report["pytorch_input_vs_onnx_int8"]["different_elements"]:
                    print(f"Digit {digit}: PyTorch/ONNX input quantization differs: "
                          f"{report['pytorch_input_vs_onnx_int8']}; UART uses ONNX input quantization")
            reports.append(report)
            status = "correct" if report["integer_prediction"]["matches_label"] else "CLASSIFICATION ERROR"
            print(f"Digit {digit}, test index {index}: 784 INT8 bytes; integer prediction "
                  f"{report['integer_prediction']['digit']} ({status}); "
                  f"integer/ONNX differences: {report['integer_vs_onnx']['different_elements']}/10")

    paths = [artifacts / f"{model}.onnx", artifacts / model / "model.json"]
    paths += [artifacts / model / info["file"] for info in metadata["parameters"].values()]
    if pytorch:
        paths.append(artifacts / f"{model.removesuffix('_int8')}_qat.pt")
    report = {"model": model, "dataset": "MNIST", "split": "test",
        "input_contract": "mnist-totensor-f32-v1",
        "preprocessing": "training.datasets.mnist_transform: ToTensor; float32 NCHW",
        "input_shape": metadata["inputs"][0]["shape"], "input_quantization": input_quant,
        "output_quantization": output_quant, "precision": config,
        "uart_expected_source": "integer", "onnxruntime_graph_optimization": "ORT_DISABLE_ALL",
        "artifact_sha256": {str(path): sha256(path) for path in paths},
        "generated_sha256": {path.name: sha256(path) for path in sorted(output.iterdir())},
        "samples": reports}
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, choices=MODELS, help="Extracted quantized classifier name")
    parser.add_argument("--artifacts-dir", type=Path, default=ROOT / "artifacts")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--digit", type=int, choices=range(10), help="Default: first test sample of every digit")
    parser.add_argument("--sample-index", type=int, help="Explicit MNIST test index; requires --digit")
    parser.add_argument("--output", type=Path, required=True, help="New directory outside reference fixtures")
    parser.add_argument("--download", action="store_true", help="Allow downloading MNIST if absent")
    parser.add_argument("--pytorch", action="store_true", help="Also run the selected saved QAT checkpoint")
    parser.add_argument("--requantize-fractional-bits", type=int, default=32)
    parser.add_argument("--softmax-fractional-bits", type=int, default=24)
    args = parser.parse_args(argv)
    if args.sample_index is not None and args.digit is None:
        parser.error("--sample-index requires --digit")
    try:
        generate_uart_tests(args.output, [args.digit] if args.digit is not None else list(range(10)),
            model=args.model, artifacts=args.artifacts_dir, data_dir=args.data_dir,
            download=args.download, sample_index=args.sample_index, pytorch=args.pytorch,
            precision={"requantize_fractional_bits": args.requantize_fractional_bits,
                       "softmax_fractional_bits": args.softmax_fractional_bits})
    except (KeyError, ValueError, FileNotFoundError, FileExistsError, RuntimeError) as error:
        parser.exit(1, f"Cannot generate UART samples: {error}\n")


if __name__ == "__main__":
    main()
