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


def quantize_tensor(array, bits):
    """
    Symmetric signed integer quantization.

    float_value ~= integer_value * scale
    """

    q_min = -(2 ** (bits - 1))
    q_max = (2 ** (bits - 1)) - 1

    array = array.astype(np.float64)

    max_abs = np.max(np.abs(array))

    if max_abs == 0:
        scale = 1.0
        quantized = np.zeros_like(array, dtype=np.int64)

        return quantized, scale

    scale = max_abs / q_max

    quantized = np.round(array / scale)

    quantized = np.clip(
        quantized,
        q_min,
        q_max,
    ).astype(np.int64)

    return quantized, scale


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


def export_parameters(model, output_dir, bits):
    parameters = {}

    for initializer in model.graph.initializer:
        array = numpy_helper.to_array(initializer)

        quantized, scale = quantize_tensor(
            array,
            bits,
        )

        filename = (
            f"{sanitize_name(initializer.name)}.hex"
        )

        output_path = output_dir / filename

        write_hex(
            quantized,
            output_path,
            bits,
        )

        parameters[initializer.name] = {
            "file": filename,
            "shape": list(array.shape),
            "elements": int(array.size),
            "original_type": str(array.dtype),
            "type": f"int{bits}",
            "bits": bits,
            "signed": True,
            "scale": scale,
            "zero_point": 0,
        }

        print(
            f"Exported parameter: "
            f"{initializer.name} -> {filename}"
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

    parameters = export_parameters(
        model,
        output_dir,
        args.bits,
    )

    description = {
        "name": args.model,

        "source": onnx_path.name,

        "parameter_format": {
            "type": "signed_integer",
            "bits": args.bits,
            "encoding": "twos_complement",
            "values_per_line": 1,
        },

        "inputs": extract_inputs(model),

        "outputs": extract_outputs(model),

        "nodes": extract_nodes(model),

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