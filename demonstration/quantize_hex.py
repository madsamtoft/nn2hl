"""Quantize grayscale HEX for MNIST image models. Supply already noisy pixels for denoising."""

import argparse
import json
import math
from pathlib import Path
import sys

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import numpy as np
import onnx

from extract.graph import extract_inputs
from extract.quantization import extract_quantization
from training.datasets import mnist_transform
from training.models import get_model_spec
from verification.reference.io import get_quantization
from verification.reference.onnx_reference import quantize_reference


def quantize_pixels(pixels, model, artifacts=Path("artifacts")):
    spec = get_model_spec(model.removesuffix("_int8"))
    metadata = json.loads((artifacts / model / "model.json").read_text())
    inputs = metadata["inputs"]
    if len(inputs) != 1 or spec.dataset != "mnist" or inputs[0]["shape"] != [1, 1, 28, 28]:
        raise ValueError(f"{model} does not accept a single 28x28 MNIST grayscale image")
    image = inputs[0]
    count = math.prod(image["shape"])
    if len(pixels) != count:
        raise ValueError(f"Expected {count} pixel bytes, got {len(pixels)}")

    graph = onnx.load(artifacts / f"{model}.onnx")
    if extract_inputs(graph) != inputs or image["type"] != "TensorProto.FLOAT":
        raise ValueError("Expected matching float32 ONNX and extracted inputs")
    consumers = [node for node in graph.graph.node if image["name"] in node.input]
    if len(consumers) != 1 or consumers[0].op_type != "QuantizeLinear":
        raise ValueError("Expected one direct ONNX input QuantizeLinear consumer")
    quant, _ = get_quantization(metadata)
    if extract_quantization(graph).get(image["name"]) != quant:
        raise ValueError("ONNX input quantization differs from extracted model metadata")
    if (quant["type"] != "int8" or not math.isfinite(quant["scale"]) or quant["scale"] <= 0
            or type(quant["zero_point"]) is not int or not -128 <= quant["zero_point"] <= 127):
        raise ValueError("Expected a positive finite scale and signed INT8 input quantization")

    # Apply only the dataset transform. Any noise is already present in the image.
    raw = np.frombuffer(pixels, dtype=np.uint8).copy().reshape(image["shape"][-2:])
    values = mnist_transform()(raw).unsqueeze(0).numpy()
    return quantize_reference(values, quant).tobytes()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, help="Extracted MNIST model, e.g. mnist_int8")
    parser.add_argument("--input", type=Path, required=True, help="784 raw grayscale HEX bytes")
    parser.add_argument("--output", type=Path, required=True, help="New .quantized-i8.hex file")
    args = parser.parse_args()

    try:
        pixels = bytes.fromhex(args.input.read_text(encoding="ascii"))
        if ".raw-u8." in args.output.name:
            raise ValueError("Quantized UART files cannot use a .raw-u8. filename")
        quantized = quantize_pixels(pixels, args.model)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="ascii") as output:
            output.write(quantized.hex("\n").upper() + "\n")
    except (OSError, ValueError, RuntimeError, KeyError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
