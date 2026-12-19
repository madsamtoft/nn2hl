"""Convert signed FPGA output HEX to unsigned HEX, mapping [0, 1] to [0, 255]."""

import argparse
import json
import math
from pathlib import Path
import sys

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import numpy as np

from verification.reference.io import get_quantization
from verification.reference.onnx_reference import dequantize, quantize_reference


def requantize_output(data, metadata):
    """Preserve tensor order and saturate values outside the unit interval."""
    if len(metadata["outputs"]) != 1:
        raise ValueError("Expected a single model output")
    count = math.prod(metadata["outputs"][0]["shape"])
    if count <= 0 or len(data) != count:
        raise ValueError(f"Expected {count} output bytes, got {len(data)}")

    _, quant = get_quantization(metadata)
    scale, zero = quant["scale"], quant["zero_point"]
    if (quant["type"] != "int8" or not math.isfinite(scale) or scale <= 0
            or type(zero) is not int or not -128 <= zero <= 127):
        raise ValueError("Expected a positive finite scale and signed INT8 output quantization")

    values = dequantize(np.frombuffer(data, dtype=np.int8), scale, zero)
    target = {"type": "uint8", "scale": 1 / 255, "zero_point": 0}
    return quantize_reference(values, target).tobytes()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, help="Extracted model, e.g. denoising_cnn_int8")
    parser.add_argument("--input", type=Path, required=True, help="INT8 HEX saved by fpga_uart.py --output")
    parser.add_argument("--output", type=Path, required=True, help="New unsigned HEX file, one byte per line")
    args = parser.parse_args()

    try:
        metadata = json.loads((Path("artifacts") / args.model / "model.json").read_text())
        data = bytes.fromhex(args.input.read_text(encoding="ascii"))
        result = requantize_output(data, metadata)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="ascii") as output:
            output.write(result.hex("\n").upper() + "\n")
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
