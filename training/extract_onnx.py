import argparse
import json
import re
from pathlib import Path

import numpy as np
import onnx
from onnx import helper, numpy_helper


ROOT = Path(__file__).resolve().parent.parent
ARTIFACT_DIR = ROOT / "artifacts"


def parse_args():
    parser = argparse.ArgumentParser(
        description="Export an ONNX model for Chisel"
    )

    parser.add_argument(
        "model",
        help="Model name without .onnx extension",
    )

    parser.add_argument(
        "--bits",
        type=int,
        default=8,
        help="Signed parameter bit width",
    )

    return parser.parse_args()

def sanitize_name(name):
    """
    Convert ONNX tensor names into safe filenames.

    Example:
        conv.weight -> conv_weight
    """

    return re.sub(r"[^a-zA-Z0-9_-]", "_", name)

def get_shape(value_info):
    tensor_type = value_info.type.tensor_type

    if not tensor_type.HasField("shape"):
        return []

    shape = []

    for dim in tensor_type.shape.dim:
        if dim.HasField("dim_value"):
            shape.append(dim.dim_value)
        elif dim.HasField("dim_param"):
            shape.append(dim.dim_param)
        else:
            shape.append(None)

    return shape

def get_dtype(value_info):
    return helper.tensor_dtype_to_string(
        value_info.type.tensor_type.elem_type
    )

def write_hex(array, path, bits):
    """
    Write signed integer values as two's-complement hexadecimal.

    One value per line.
    """

    if bits % 4 != 0:
        raise ValueError(
            "Bit width must be divisible by 4 for hex output"
        )

    hex_digits = bits // 4
    mask = (1 << bits) - 1

    flattened = array.flatten()

    with path.open("w") as file:
        for value in flattened:
            unsigned_value = int(value) & mask

            file.write(
                f"{unsigned_value:0{hex_digits}X}\n"
            )

def convert_attribute(value):
    """
    Convert ONNX attribute values into JSON-compatible values.
    """

    if isinstance(value, bytes):
        return value.decode("utf-8")

    if isinstance(value, np.ndarray):
        return value.tolist()

    if isinstance(value, np.generic):
        return value.item()

    if isinstance(value, onnx.TensorProto):
        return numpy_helper.to_array(value).tolist()

    if isinstance(value, (list, tuple)):
        return [
            convert_attribute(item)
            for item in value
        ]

    return value

def extract_attributes(node):
    attributes = {}

    for attribute in node.attribute:
        value = helper.get_attribute_value(attribute)

        attributes[attribute.name] = convert_attribute(value)

    return attributes

def get_initializer_map(model):
    return {
        initializer.name: numpy_helper.to_array(initializer)
        for initializer in model.graph.initializer
    }

def scalar_value(array):
    return np.asarray(array).reshape(-1)[0].item()

def get_identity_map(model):
    return {
        node.output[0]: node.input[0]
        for node in model.graph.node
        if node.op_type == "Identity"
           and len(node.input) == 1
           and len(node.output) == 1
    }

def resolve_initializer(name, initializers, identities):
    """
    Follow Identity nodes until an initializer is found.
    """

    visited = set()

    while name not in initializers:
        if name in visited:
            return None

        visited.add(name)

        if name not in identities:
            return None

        name = identities[name]

    return initializers[name]

def export_bias(bias_name, input_scale, weight_scale, initializers, output_dir):
    if bias_name not in initializers:
        return None

    bias = initializers[bias_name].astype(np.float64)

    bias_scale = input_scale * weight_scale

    quantized = np.round(
        bias / bias_scale
    ).astype(np.int32)

    filename = f"{sanitize_name(bias_name)}.hex"

    write_hex(
        quantized,
        output_dir / filename,
        32,
        )

    return {
        "file": filename,
        "shape": list(bias.shape),
        "elements": int(bias.size),
        "type": "int32",
        "bits": 32,
        "signed": True,
        "scale": bias_scale,
        "zero_point": 0,
    }

def export_parameters(model, output_dir):
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)

    parameters = {}

    for node in model.graph.node:
        if node.op_type != "QuantizeLinear":
            continue

        if len(node.input) < 3:
            continue

        data_name = node.input[0]
        scale_name = node.input[1]
        zero_point_name = node.input[2]

        # Only static tensors such as weights.
        if data_name not in initializers:
            continue

        array = initializers[data_name]

        # We only want floating-point parameters being quantized.
        if not np.issubdtype(array.dtype, np.floating):
            continue

        scale_array = resolve_initializer(
            scale_name,
            initializers,
            identities,
        )

        zero_point_array = resolve_initializer(
            zero_point_name,
            initializers,
            identities,
        )

        if scale_array is None or zero_point_array is None:
            continue

        scale = scalar_value(scale_array)
        zero_point = scalar_value(zero_point_array)

        if zero_point_array.dtype == np.int8:
            q_min = -128
            q_max = 127
            bits = 8
        elif zero_point_array.dtype == np.uint8:
            q_min = 0
            q_max = 255
            bits = 8
        else:
            continue

        quantized = (
                np.round(array.astype(np.float64) / scale)
                + zero_point
        )

        quantized = np.clip(
            quantized,
            q_min,
            q_max,
        ).astype(zero_point_array.dtype)

        filename = f"{sanitize_name(data_name)}.hex"

        write_hex(
            quantized,
            output_dir / filename,
            bits,
            )

        parameters[data_name] = {
            "file": filename,
            "shape": list(array.shape),
            "elements": int(array.size),
            "type": str(quantized.dtype),
            "bits": bits,
            "signed": np.issubdtype(
                quantized.dtype,
                np.signedinteger,
            ),
            "scale": scale,
            "zero_point": zero_point,
        }

        print(
            f"Exported quantized parameter: "
            f"{data_name} -> {filename}"
        )

    return parameters

def extract_nodes(model):
    nodes = []

    for index, node in enumerate(model.graph.node):
        nodes.append(
            {
                "index": index,
                "name": node.name or f"node_{index}",
                "type": node.op_type,
                "inputs": list(node.input),
                "outputs": list(node.output),
                "attributes": extract_attributes(node),
            }
        )

    return nodes

def extract_inputs(model):
    initializer_names = {
        initializer.name
        for initializer in model.graph.initializer
    }

    inputs = []

    for value in model.graph.input:
        # Parameters can appear as graph inputs in some ONNX models.
        if value.name in initializer_names:
            continue

        inputs.append(
            {
                "name": value.name,
                "shape": get_shape(value),
                "type": get_dtype(value),
            }
        )

    return inputs

def extract_outputs(model):
    outputs = []

    for value in model.graph.output:
        outputs.append(
            {
                "name": value.name,
                "shape": get_shape(value),
                "type": get_dtype(value),
            }
        )

    return outputs

def extract_quantization(model):
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)

    quantization = {}

    for node in model.graph.node:
        if node.op_type != "QuantizeLinear":
            continue

        if len(node.input) < 3:
            continue

        data_name = node.input[0]
        scale_name = node.input[1]
        zero_point_name = node.input[2]

        scale_array = resolve_initializer(
            scale_name,
            initializers,
            identities,
        )

        zero_point_array = resolve_initializer(
            zero_point_name,
            initializers,
            identities,
        )

        if scale_array is None or zero_point_array is None:
            continue

        quantization[data_name] = {
            "scale": scalar_value(scale_array),
            "zero_point": scalar_value(zero_point_array),
            "type": str(zero_point_array.dtype),
        }

    return quantization

def export_operators(model, output_dir):
    operators = sorted({
        node.op_type
        for node in model.graph.node
    })

    output_path = output_dir / "operators.txt"

    with output_path.open("w") as file:
        for operator in operators:
            file.write(f"{operator}\n")

    print(f"Exported operators: {output_path}")

def main():
    args = parse_args()

    onnx_path = ARTIFACT_DIR / f"{args.model}.onnx"

    output_dir = ARTIFACT_DIR / args.model

    if not onnx_path.exists():
        raise FileNotFoundError(
            f"ONNX model not found: {onnx_path}"
        )

    print(f"Loading ONNX model: {onnx_path}")

    model = onnx.load(onnx_path)

    onnx.checker.check_model(model)

    print("ONNX model is valid.")

    output_dir.mkdir(
        parents=True,
        exist_ok=True,
    )

    # Export used operators.
    export_operators(
        model,
        output_dir,
    )

    # Export INT8 weights.
    parameters = export_parameters(
        model,
        output_dir,
    )

    # Extract quantization information once.
    initializers = get_initializer_map(model)
    quantization = extract_quantization(model)

    # Export Conv bias as INT32.
    conv_bias = export_bias(
        "conv.bias",
        quantization["input"]["scale"],
        quantization["conv.weight"]["scale"],
        initializers,
        output_dir,
    )

    if conv_bias is not None:
        parameters["conv.bias"] = conv_bias

    # Export fully-connected bias as INT32.
    fc_bias = export_bias(
        "fc.bias",
        quantization["/Flatten_output_0"]["scale"],
        quantization["fc.weight"]["scale"],
        initializers,
        output_dir,
    )

    if fc_bias is not None:
        parameters["fc.bias"] = fc_bias

    description = {
        "name": args.model,
        "source": onnx_path.name,

        "parameter_format": {
            "encoding": "twos_complement",
            "values_per_line": 1,
        },

        "inputs": extract_inputs(model),
        "outputs": extract_outputs(model),
        "nodes": extract_nodes(model),

        "quantization": quantization,

        "parameters": parameters,
    }

    json_path = output_dir / "model.json"

    with json_path.open("w") as file:
        json.dump(
            description,
            file,
            indent=4,
        )

    print(f"Exported model description: {json_path}")

if __name__ == "__main__":
    main()