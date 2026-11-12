"""Extraction of tensor quantization metadata from QDQ graphs."""

import numpy as np

from .graph import (
    get_identity_map,
    get_initializer_map,
    resolve_initializer,
    resolve_quantized_source,
    scalar_value,
    extract_attributes,
)

def quantization_parameters(node, model):
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)
    scale = resolve_initializer(node.input[1], initializers, identities)
    zero = resolve_initializer(node.input[2], initializers, identities)
    if scale is None or zero is None or scale.size != 1 or zero.size != 1:
        raise ValueError(f"Quantizer '{node.name}' requires static per-tensor parameters")
    value = scalar_value(scale)
    if not np.isfinite(value) or value <= 0:
        raise ValueError(f"Quantizer '{node.name}' requires a positive finite scale")
    return {"scale": value, "zero_point": scalar_value(zero), "type": str(zero.dtype)}

def extract_quantization(model):
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)
    quantization = {}

    for node in model.graph.node:
        if node.op_type != "QuantizeLinear" or len(node.input) < 3:
            continue

        data_name, scale_name, zero_point_name = node.input[:3]
        scale_array = resolve_initializer(scale_name, initializers, identities)
        zero_point_array = resolve_initializer(zero_point_name, initializers, identities)
        if scale_array is None or zero_point_array is None:
            continue

        if not np.all(np.isfinite(scale_array)) or not np.all(scale_array > 0):
            raise ValueError(f"Quantizer '{node.name}' requires positive finite scales")
        quantization[data_name] = {
            "scale": scalar_value(scale_array) if scale_array.size == 1 else scale_array.tolist(),
            "zero_point": scalar_value(zero_point_array) if zero_point_array.size == 1 else zero_point_array.tolist(),
            "type": str(zero_point_array.dtype),
        }
        if scale_array.size > 1:
            quantization[data_name]["axis"] = extract_attributes(node).get("axis", 1)
    return quantization

def make_quantization_description(tensor_name, quantization):
    if tensor_name not in quantization:
        raise KeyError(f"No quantization information for tensor '{tensor_name}'")

    q = quantization[tensor_name]
    dtype = np.dtype(q["type"])
    return {
        "tensor": tensor_name,
        "type": q["type"],
        "bits": dtype.itemsize * 8,
        "signed": np.issubdtype(dtype, np.signedinteger),
        "scale": q["scale"],
        "zero_point": q["zero_point"],
        **({"axis": q["axis"]} if "axis" in q else {}),
    }

def make_input_quantization_description(tensor_name, producers, quantization):
    hardware_source, quantization_source = resolve_quantized_source(tensor_name, producers)
    if quantization_source not in quantization:
        quantization_source = hardware_source
    description = make_quantization_description(quantization_source, quantization)
    description["tensor"] = hardware_source
    return description
