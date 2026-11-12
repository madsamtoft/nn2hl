"""Quantized weight and bias export."""

import numpy as np

from .graph import (
    get_identity_map,
    get_initializer_map,
    get_producer_map,
    get_consumer_map,
    resolve_hardware_source,
    resolve_initializer,
    resolve_quantized_source,
    scalar_value,
    extract_attributes,
)
from .serialization import sanitize_name, write_hex

def export_bias(bias_name, input_scale, weight_scale, initializers, output_dir):
    if bias_name not in initializers:
        return None

    bias = initializers[bias_name].astype(np.float64)
    bias_scale = np.asarray(input_scale) * weight_scale
    quantized = np.round(bias / bias_scale).astype(np.int32)
    filename = f"{sanitize_name(bias_name)}.hex"
    write_hex(quantized, output_dir / filename, 32)
    return {
        "file": filename,
        "shape": list(bias.shape),
        "elements": int(bias.size),
        "type": "int32",
        "bits": 32,
        "signed": True,
        "scale": bias_scale.tolist(),
        "zero_point": 0,
    }

def export_biases(model, initializers, quantization, output_dir, parameters):
    from .operators.matmul import projection_bias
    producers = get_producer_map(model)
    consumers = get_consumer_map(model)
    for node in model.graph.node:
        if node.op_type == "MatMul":
            _, bias_name = projection_bias(node, producers, consumers, initializers)
            if bias_name is None:
                continue
        elif node.op_type in {"Conv", "Gemm"} and len(node.input) >= 3 and node.input[2]:
            bias_name = resolve_hardware_source(node.input[2], producers)
        else:
            continue

        input_name, input_quantization = resolve_quantized_source(node.input[0], producers)
        weight_name, weight_quantization = resolve_quantized_source(node.input[1], producers)
        if input_quantization not in quantization:
            input_quantization = input_name
        if weight_quantization not in quantization:
            weight_quantization = weight_name
        if input_quantization not in quantization or weight_quantization not in quantization:
            continue

        bias = export_bias(
            bias_name,
            quantization[input_quantization]["scale"],
            quantization[weight_quantization]["scale"],
            initializers,
            output_dir,
        )
        if bias is not None:
            parameters[bias_name] = bias
            print(f"Exported quantized bias: {bias_name} -> {bias['file']}")

def export_parameters(model, output_dir):
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)
    parameters = {}

    for node in model.graph.node:
        if node.op_type != "QuantizeLinear" or len(node.input) < 3:
            continue

        data_name, scale_name, zero_point_name = node.input[:3]
        if data_name not in initializers:
            continue

        array = initializers[data_name]
        if not np.issubdtype(array.dtype, np.floating):
            continue

        scale_array = resolve_initializer(scale_name, initializers, identities)
        zero_point_array = resolve_initializer(zero_point_name, initializers, identities)
        if scale_array is None or zero_point_array is None:
            continue

        scale = scalar_value(scale_array) if scale_array.size == 1 else scale_array.tolist()
        zero_point = scalar_value(zero_point_array) if zero_point_array.size == 1 else zero_point_array.tolist()
        if zero_point_array.dtype == np.int8:
            q_min, q_max, bits = -128, 127, 8
        elif zero_point_array.dtype == np.uint8:
            q_min, q_max, bits = 0, 255, 8
        else:
            continue

        axis = extract_attributes(node).get("axis", 1) % array.ndim
        broadcast = [1] * array.ndim
        broadcast[axis] = -1
        scales = np.asarray(scale).reshape(broadcast) if scale_array.size > 1 else scale
        zeros = np.asarray(zero_point).reshape(broadcast) if zero_point_array.size > 1 else zero_point
        quantized = np.round(array.astype(np.float64) / scales) + zeros
        quantized = np.clip(quantized, q_min, q_max).astype(zero_point_array.dtype)
        filename = f"{sanitize_name(data_name)}.hex"
        write_hex(quantized, output_dir / filename, bits)
        parameters[data_name] = {
            "file": filename,
            "shape": list(array.shape),
            "elements": int(array.size),
            "type": str(quantized.dtype),
            "bits": bits,
            "signed": np.issubdtype(quantized.dtype, np.signedinteger),
            "scale": scale,
            "zero_point": zero_point,
            **({"axis": axis} if scale_array.size > 1 else {}),
        }
        print(f"Exported quantized parameter: {data_name} -> {filename}")
    return parameters
