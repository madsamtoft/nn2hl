import argparse
import json
import re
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
    create_model_session,
    quantize_reference,
    dequantize,
    get_integer_range,
)

from reference.graph import (
    generate_node_references,
)
from reference.provenance import sha256, vector_paths

ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / "artifacts"
VERIFICATION = ROOT / "verification"

def parse_args(argv=None):
    parser = argparse.ArgumentParser()
    model_group = parser.add_mutually_exclusive_group(required=True)
    model_group.add_argument("--model",help="Model name, e.g. simple_mnist_int8")
    model_group.add_argument("--all", action="store_true", help="Generate references for all compiled models")
    parser.add_argument("--tests", type=int, default=10)
    parser.add_argument("--seed", type=int, default=None)
    parser.add_argument("--reference-source", choices=("integer", "onnx"), default="integer")
    parser.add_argument("--requantize-fractional-bits", type=int, default=32)
    parser.add_argument("--softmax-fractional-bits", type=int, default=24)
    return parser.parse_args(argv)

def generate_model(model_name, tests, seed, config, reference_source="integer"):
    if type(tests) is not int or tests <= 0:
        raise ValueError(f"Reference test count must be positive, got {tests}")
    if reference_source not in {"integer", "onnx"}:
        raise ValueError(f"Unknown reference source: {reference_source}")
    # Paths
    onnx_path = ARTIFACTS / f"{model_name}.onnx"

    if not onnx_path.exists():
        raise FileNotFoundError(f"ONNX model not found: {onnx_path}")

    vector_root = VERIFICATION / "vectors"
    if reference_source == "onnx":
        vector_root = vector_root / "onnx"
    output_directory = vector_root / model_name
    manifest_path = output_directory / "reference.json"
    if manifest_path.exists():
        previous = json.loads(manifest_path.read_text())
        if previous.get("reference_source") != reference_source:
            raise ValueError(f"Refusing to overwrite references from another source: {manifest_path}")
    output_directory.mkdir(parents=True, exist_ok=True)

    # Load model metadata
    model_json = load_model_json(model_name)
    expected_paths = list(vector_paths(model_json, tests))  # Reject name collisions before writing.
    parameters = load_parameters(model_json, model_name)
    input_shape = model_json["inputs"][0]["shape"]

    if input_shape[0] != 1:
        raise ValueError("Reference generator currently supports batch size 1")

    input_quant, output_quant = get_quantization(model_json)
    input_min, input_max, input_dtype = (get_integer_range(input_quant["type"]))
    input_name = (model_json["inputs"][0]["name"])
    output_tensor = (model_json["outputs"][0]["tensor"])
    output_shape = tuple(model_json["outputs"][0]["shape"])
    rng = np.random.default_rng(seed)

    # Execute the original graph, including its final Q/DQ and shape operations.
    session = create_model_session(onnx_path)
    if len(session.get_inputs()) != 1 or len(session.get_outputs()) != 1:
        raise ValueError("Reference generation requires one ONNX input and output")
    onnx_input = session.get_inputs()[0]
    onnx_output = session.get_outputs()[0].name

    print(f"Model:       {model_name}")
    print(f"ONNX:        {onnx_path}")
    print(f"ONNX graph optimization: {session.get_session_options().graph_optimization_level.name}")
    print(f"Input:       {onnx_input.name}")
    print(f"Input shape: {input_shape}")
    print(f"Tests:       {tests}; seed: {seed}")
    print(f"Model reference source: {reference_source}; node references: integer")
    print(f"Vectors:     {output_directory}")

    comparisons = []
    # A failed/interrupted run must never leave an apparently complete cohort.
    marker = output_directory / '.reference-in-progress'
    marker.write_text(f"model={model_name} source={reference_source} tests={tests}\n")
    manifest_path.unlink(missing_ok=True)
    for test_index in range(tests):
        # Generate quantized input identically in both modes.
        quantized_input = rng.integers(input_min, input_max + 1,
                                      size=input_shape, dtype=np.int16).astype(input_dtype)
        quantized_tensors = {input_name: quantized_input}

        if onnx_input.type == "tensor(float)":
            onnx_values = dequantize(quantized_input, scale=input_quant["scale"],
                                     zero_point=input_quant["zero_point"])
        elif onnx_input.type == f"tensor({input_quant['type']})":
            onnx_values = quantized_input
        else:
            raise ValueError(f"Unsupported ONNX input type: {onnx_input.type}")

        reference_output = session.run([onnx_output], {onnx_input.name: onnx_values})[0]
        if reference_output.shape != output_shape:
            raise ValueError(f"ONNX output shape {reference_output.shape} differs from model shape {output_shape}")
        quantized_output = quantize_reference(reference_output, output_quant).reshape(output_shape[1:])

        # Node vectors always describe the extracted integer implementation.
        hardware_values = generate_node_references(model_json, parameters, quantized_tensors, output_directory,
                                                   test_index, config)
        hardware_output = hardware_values[output_tensor]
        # The Reshape reference can retain batch=1; HEX order is unchanged.
        if hardware_output.shape == output_shape:
            hardware_output = hardware_output.reshape(output_shape[1:])
        if hardware_output.shape != quantized_output.shape:
            raise ValueError(f"Integer output shape {hardware_output.shape} differs from ONNX shape {quantized_output.shape}")
        difference = hardware_output.astype(np.int64) - quantized_output.astype(np.int64)
        comparison = {
            "index": test_index,
            "different_elements": int(np.count_nonzero(difference)),
            "max_absolute_difference": int(np.abs(difference).max()),
        }
        comparisons.append(comparison)
        print(f"[{test_index:03d}] Integer vs ONNX: {comparison['different_elements']}/{difference.size} "
              f"different elements; max absolute difference: {comparison['max_absolute_difference']}")

        model_input_path = output_directory / f"input_{test_index:03d}.hex"
        model_output_path = output_directory / f"output_{test_index:03d}.hex"
        write_hex(model_input_path, quantized_input)
        expected = hardware_output if reference_source == "integer" else quantized_output
        write_hex(model_output_path, expected)
        print(f"[{test_index:03d}] {model_input_path.name} -> {model_output_path.name}")

    manifest = {
        "schema_version": 2,
        "test_indices": list(range(tests)),
        "reference_source": reference_source,
        "node_reference_source": "integer",
        "model": model_name,
        "tests": tests,
        "seed": seed,
        "precision": config,
        "input_shape": input_shape,
        "output_shape": output_shape,
        "input_quantization": input_quant,
        "output_quantization": output_quant,
        "onnx_output": onnx_output,
        "integer_output_tensor": output_tensor,
        "onnxruntime_version": ort.__version__,
        "onnxruntime_graph_optimization": session.get_session_options().graph_optimization_level.name,
        "numpy_version": np.__version__,
        "integer_vs_onnx": comparisons,
        "onnx_sha256": sha256(onnx_path),
        "model_sha256": sha256(ARTIFACTS / model_name / "model.json"),
        "parameter_sha256": {
            p["file"]: sha256(ARTIFACTS / model_name / p["file"])
            for p in model_json["parameters"].values()
        },
        "vector_sha256": {path.as_posix(): sha256(output_directory / path) for path in expected_paths},
    }
    # Remove only obsolete generated HEX pairs; unrelated files are never deleted.
    expected = set(expected_paths)
    for path in output_directory.rglob('*.hex'):
        relative = path.relative_to(output_directory)
        owned = len(relative.parts) == 1 or (len(relative.parts) == 3 and relative.parts[0] == 'nodes')
        if (owned and re.fullmatch(r'(input|output)_\d+\.hex', path.name) and relative not in expected):
            path.unlink()
    for directory in (output_directory / 'nodes').glob('*'):
        if directory.is_dir() and not directory.is_symlink() and not any(directory.iterdir()):
            directory.rmdir()
    temporary_manifest = output_directory / '.reference.json.tmp'
    temporary_manifest.write_text(json.dumps(manifest, indent=2) + "\n")
    temporary_manifest.replace(manifest_path)
    marker.unlink()

def main():
    args = parse_args()
    models = (get_models() if args.all else [args.model])
    if not models:
        raise ValueError("No compiled models found")

    for model_name in models:
        print(f"Generating references for {model_name}")
        config = { "requantize_fractional_bits": args.requantize_fractional_bits, "softmax_fractional_bits": args.softmax_fractional_bits }
        generate_model(model_name, args.tests, args.seed, config, args.reference_source)

if __name__ == "__main__":
    main()
