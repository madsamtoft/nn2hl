import argparse
import tempfile
from pathlib import Path

import numpy as np
import onnxruntime as ort

from reference.io import (
    load_model_json,
    load_parameters,
    write_hex,
    get_models,
    get_quantization,
)

from reference.onnx_reference import (
    create_debug_model,
    quantize_reference,
    dequantize,
    get_integer_range,
)

from reference.graph import (
    generate_node_references,
)

ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / "artifacts"
VERIFICATION = ROOT / "verification"

def parse_args():
    parser = argparse.ArgumentParser()
    model_group = parser.add_mutually_exclusive_group(required=True)
    model_group.add_argument("--model",help="Model name, e.g. simple_mnist_int8")
    model_group.add_argument("--all", action="store_true", help="Generate references for all compiled models")
    parser.add_argument("--tests", type=int, default=10)
    parser.add_argument("--seed", type=int, default=None)
    return parser.parse_args()

def generate_model(model_name, tests, seed):
    # Paths
    onnx_path = ARTIFACTS / f"{model_name}.onnx"

    if not onnx_path.exists():
        raise FileNotFoundError(
            f"ONNX model not found: {onnx_path}"
        )

    output_directory = (
            VERIFICATION
            / "vectors"
            / model_name
    )

    output_directory.mkdir(
        parents=True,
        exist_ok=True,
    )

    # Load model metadata
    model_json = load_model_json(model_name)

    parameters = load_parameters(
        model_json,
        model_name,
    )

    input_shape = model_json["inputs"][0]["shape"]

    if input_shape[0] != 1:
        raise ValueError(
            "Reference generator currently supports batch size 1"
        )

    input_quant, output_quant = get_quantization(
        model_json
    )

    input_min, input_max, input_dtype = (
        get_integer_range(
            input_quant["type"]
        )
    )

    input_name = (
        model_json["inputs"][0]["name"]
    )

    output_tensor = (
        model_json["outputs"][0]["tensor"]
    )

    rng = np.random.default_rng(seed)

    # Create ONNX model exposing the final internal tensor
    with tempfile.TemporaryDirectory() as temp_directory:
        debug_onnx_path = (
                Path(temp_directory)
                / f"{model_name}_debug.onnx"
        )

        create_debug_model(
            onnx_path,
            debug_onnx_path,
            [output_tensor],
        )

        session = ort.InferenceSession(
            str(debug_onnx_path),
            providers=[
                "CPUExecutionProvider"
            ],
        )

        onnx_input = session.get_inputs()[0]

        print(f"Model:       {model_name}")
        print(f"ONNX:        {onnx_path}")
        print(f"Input:       {onnx_input.name}")
        print(f"Input shape: {input_shape}")
        print(f"Tests:       {tests}")
        print(f"Vectors:     {output_directory}")

        for test_index in range(tests):
            # Generate quantized input
            quantized_input = rng.integers(
                input_min,
                input_max + 1,
                size=input_shape,
                dtype=np.int16,
                ).astype(input_dtype)

            # Convert to floating-point ONNX input
            float_input = dequantize(
                quantized_input,
                scale=input_quant["scale"],
                zero_point=input_quant["zero_point"],
            )

            # Full-model ONNX reference
            reference_output = session.run(
                [output_tensor],
                {
                    onnx_input.name: float_input
                },
            )[0]

            quantized_output = quantize_reference(
                reference_output,
                output_quant,
            )

            # Individual hardware-node references
            generate_node_references(
                model_json,
                parameters,
                {
                    input_name: quantized_input
                },
                output_directory,
                test_index,
            )

            # Full-model vectors
            model_input_path = (
                    output_directory
                    / f"input_{test_index:03d}.hex"
            )

            model_output_path = (
                    output_directory
                    / f"output_{test_index:03d}.hex"
            )

            write_hex(
                model_input_path,
                quantized_input,
            )

            write_hex(
                model_output_path,
                quantized_output,
            )

            print(
                f"[{test_index:03d}] "
                f"{model_input_path.name} -> "
                f"{model_output_path.name}"
            )

def main():
    args = parse_args()
    models = (get_models() if args.all else [args.model])
    if not models:
        raise ValueError("No compiled models found")

    for model_name in models:
        print(f"Generating references for {model_name}")
        generate_model(model_name, args.tests, args.seed)

if __name__ == "__main__":
    main()