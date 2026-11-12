"""End-to-end ONNX-to-hardware-description extraction pipeline."""

import json
import shutil
import tempfile
from pathlib import Path

import onnx

from .graph import (
    extract_inputs,
    extract_outputs,
    get_initializer_map,
    get_producer_map,
    resolve_hardware_source,
)
from .operators import extract_hardware_nodes
from .parameters import export_biases, export_parameters
from .paths import validate_paths
from .quantization import extract_quantization
from .folding import fold_constant_transposes

def export_operators(nodes, output_dir):
    operators = set()
    for node in nodes:
        operators.add(node["type"])
        activation = node.get("activation")
        if activation is not None:
            operators.add(activation.capitalize())

    output_path = output_dir / "operators.txt"
    with output_path.open("w") as file:
        for operator in sorted(operators):
            file.write(f"{operator}\n")
    print(f"Exported operators: {output_path}")

def extract_model(onnx_path, output_dir):
    onnx_path = Path(onnx_path)
    output_dir = Path(output_dir)
    print(f"Loading ONNX model: {onnx_path}")
    model = onnx.load(onnx_path)
    onnx.checker.check_model(model)
    model = fold_constant_transposes(model)
    onnx.checker.check_model(model)
    print("ONNX model is valid.")

    output_dir.mkdir(parents=True, exist_ok=True)
    initializers = get_initializer_map(model)
    quantization = extract_quantization(model)
    if not quantization:
        raise ValueError(
            f"Model '{onnx_path.stem}' has no supported quantization metadata; "
            "extract a quantized ONNX model"
        )

    parameters = export_parameters(model, output_dir)
    export_biases(model, initializers, quantization, output_dir, parameters)
    output_aliases = {}
    hardware_nodes = extract_hardware_nodes(model, quantization, parameters, output_aliases)
    export_operators(hardware_nodes, output_dir)

    description = {
        "name": onnx_path.stem,
        "source": onnx_path.name,
        "parameter_format": {"encoding": "twos_complement", "values_per_line": 1},
        "inputs": extract_inputs(model),
        "outputs": extract_outputs(model),
        "nodes": hardware_nodes,
        "quantization": quantization,
        "parameters": parameters,
    }

    producers = get_producer_map(model)
    for output in description["outputs"]:
        output["tensor"] = output_aliases.get(output["name"], resolve_hardware_source(output["name"], producers))

    json_path = output_dir / "model.json"
    with json_path.open("w") as file:
        json.dump(description, file, indent=4)
    print(f"Exported model description: {json_path}")
    return description

def extract_paths(paths):
    paths = validate_paths(paths)
    # Stage the full set so an invalid later network cannot publish a partial set.
    with tempfile.TemporaryDirectory(prefix="onnx-extract-") as temporary:
        exports = []
        for path in paths:
            staged = Path(temporary) / path.stem
            extract_model(path, staged)
            exports.append((path.with_suffix(""), staged))
        for destination, staged in exports:
            shutil.copytree(staged, destination, dirs_exist_ok=True)
            print(f"Exported model: {destination}")
