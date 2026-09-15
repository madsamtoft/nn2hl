import argparse
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort


ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / "artifacts"
VERIFICATION = ROOT / "verification"


def parse_args():
    parser = argparse.ArgumentParser()

    parser.add_argument(
        "--model",
        required=True,
        help="Model name, e.g. simple_mnist_int8",
    )

    parser.add_argument(
        "--tests",
        type=int,
        default=10,
        help="Number of reference vectors to generate",
    )

    parser.add_argument(
        "--seed",
        type=int,
        default=None,
        help="Random seed",
    )

    return parser.parse_args()


def load_model_json(model_name):
    path = ARTIFACTS / model_name / "model.json"

    if not path.exists():
        raise FileNotFoundError(f"Model JSON not found: {path}")

    with path.open() as file:
        return json.load(file)


def get_quantization(model_json):
    input_info = model_json["inputs"][0]
    output_info = model_json["outputs"][0]

    input_name = input_info["name"]

    output_tensor = output_info.get("tensor")

    if output_tensor is None:
        raise ValueError("Model output does not specify a tensor")

    quantization = model_json["quantization"]

    if input_name not in quantization:
        raise ValueError(f"No quantization information for input '{input_name}'")

    if output_tensor not in quantization:
        raise ValueError(f"No quantization information for output '{output_tensor}'")

    return quantization[input_name], quantization[output_tensor]


def get_integer_range(data_type):
    if data_type == "int8": return -128, 127, np.int8
    if data_type == "uint8": return 0, 255, np.uint8
    raise ValueError(f"Unsupported quantized type: {data_type}")


def dequantize(values, scale, zero_point):
    return (values.astype(np.float32) - zero_point) * scale


def quantize(values, scale, zero_point, data_type):
    minimum, maximum, dtype = get_integer_range(data_type)

    values = np.rint(values / scale) + zero_point

    values = np.clip(values, minimum, maximum,)

    return values.astype(dtype)


def write_hex(path, values):
    flat = values.reshape(-1)

    bits = values.dtype.itemsize * 8
    mask = (1 << bits) - 1
    digits = bits // 4

    with path.open("w") as file:
        for value in flat:
            unsigned = int(value) & mask
            file.write(
                f"{unsigned:0{digits}X}\n"
            )


def main():
    args = parse_args()

    model_name = args.model

    # ========================================================================
    # Paths
    # ========================================================================

    onnx_path = (ARTIFACTS / f"{model_name}.onnx")

    if not onnx_path.exists():
        raise FileNotFoundError(
            f"ONNX model not found: {onnx_path}"
        )

    output_directory = (VERIFICATION / "vectors" / model_name)
    output_directory.mkdir(parents=True, exist_ok=True,)

    # ========================================================================
    # Load model metadata
    # ========================================================================

    model_json = load_model_json(model_name)

    input_shape = model_json["inputs"][0]["shape"]

    if input_shape[0] != 1:
        raise ValueError("Reference generator currently supports batch size 1")

    input_quant, output_quant = get_quantization(model_json)

    input_min, input_max, input_dtype = (get_integer_range(input_quant["type"]))

    # ========================================================================
    # ONNX Runtime
    # ========================================================================

    session = ort.InferenceSession(
        str(onnx_path),
        providers=[
            "CPUExecutionProvider"
        ],
    )

    onnx_input = session.get_inputs()[0]

    print(f"Model:       {model_name}")
    print(f"ONNX:        {onnx_path}")
    print(f"Input:       {onnx_input.name}")
    print(f"Input shape: {input_shape}")
    print(f"Tests:       {args.tests}")
    print(f"Vectors:     {output_directory}")

    # ========================================================================
    # Random generator
    # ========================================================================

    rng = np.random.default_rng(args.seed)

    # ========================================================================
    # Generate reference vectors
    # ========================================================================

    for test_index in range(args.tests):

        # --------------------------------------------------------------------
        # Generate quantized input
        # --------------------------------------------------------------------

        quantized_input = rng.integers(
            input_min,
            input_max + 1,
            size=input_shape,
            dtype=np.int16,
            ).astype(input_dtype)

        # --------------------------------------------------------------------
        # Convert quantized input to ONNX floating-point input
        # --------------------------------------------------------------------

        float_input = dequantize(
            quantized_input,
            scale=input_quant["scale"],
            zero_point=input_quant["zero_point"],
        )

        # --------------------------------------------------------------------
        # Run ONNX
        # --------------------------------------------------------------------

        float_output = session.run(None, {onnx_input.name: float_input},)[0]

        # --------------------------------------------------------------------
        # Quantize ONNX output
        # --------------------------------------------------------------------

        quantized_output = quantize(
            float_output,
            scale=output_quant["scale"],
            zero_point=output_quant["zero_point"],
            data_type=output_quant["type"],
        )

        # --------------------------------------------------------------------
        # Write vectors
        # --------------------------------------------------------------------

        input_path = (output_directory / f"input_{test_index:03d}.hex")
        output_path = (output_directory / f"output_{test_index:03d}.hex")

        write_hex(input_path, quantized_input,)
        write_hex(output_path,quantized_output,)

        print(
            f"[{test_index:03d}] "
            f"{input_path.name} -> "
            f"{output_path.name}"
        )

if __name__ == "__main__":
    main()