"""Quantized weight and bias export."""

import numpy as np

from .graph import (
    get_identity_map,
    get_initializer_map,
    get_producer_map,
    resolve_hardware_source,
    resolve_initializer,
    resolve_quantized_source,
    scalar_value,
)
from .serialization import sanitize_name, write_hex
from .quantization import make_input_quantization_description

def matmul_parameter_names(node):
    # Separate storage per use: the ONNX initializer can also feed Conv/Gemm.
    return f"{node.output[0]}__matmul_weight", f"{node.output[0]}__matmul_bias"

def matmul_weight_source(node, model, producers):
    if len(node.input) != 2:
        raise ValueError(f"MatMul at '{node.name}' requires exactly two operands")
    name = resolve_hardware_source(node.input[1], producers)
    initializers = get_initializer_map(model)
    if name not in initializers:
        raise ValueError(
            f"MatMul at '{node.name}' requires a constant initializer as its right operand; "
            f"runtime or computed right operand '{name}' is unsupported"
        )
    if initializers[name].ndim != 2:
        raise ValueError(f"MatMul at '{node.name}' requires a rank-2 [IF,OF] weight")
    return name

def export_matmul_parameters(model, quantization, output_dir, parameters):
    producers = get_producer_map(model)
    initializers = get_initializer_map(model)
    for node in model.graph.node:
        if node.op_type != "MatMul":
            continue
        source = matmul_weight_source(node, model, producers)
        # Require the QAT format instead of inventing quantization at extraction.
        input_quant = make_input_quantization_description(node.input[0], producers, quantization)
        weight_quant = make_input_quantization_description(node.input[1], producers, quantization)
        if source not in parameters:
            raise ValueError(f"MatMul at '{node.name}' requires a quantized constant weight '{source}'")
        weight_name, bias_name = matmul_parameter_names(node)
        if any(name in parameters or name in initializers for name in (weight_name, bias_name)):
            raise ValueError(f"MatMul at '{node.name}' has colliding generated parameter names")
        metadata = parameters[source]
        array = initializers[source].astype(np.float64)
        limits = np.iinfo(np.dtype(metadata["type"]))
        quantized = np.clip(np.round(array / metadata["scale"]) + metadata["zero_point"],
                            limits.min, limits.max).astype(metadata["type"]).T.copy()
        filename = f"{sanitize_name(weight_name)}.hex"
        write_hex(quantized, output_dir / filename, metadata["bits"])
        parameters[weight_name] = {**metadata, "file": filename, "shape": list(quantized.shape)}
        # Linear model parsing, parameter banks and the integer reference require bias.
        parameters[bias_name] = export_bias(
            bias_name, input_quant["scale"], weight_quant["scale"],
            {bias_name: np.zeros(quantized.shape[0])}, output_dir,
        )

def export_bias(bias_name, input_scale, weight_scale, initializers, output_dir):
    if bias_name not in initializers:
        return None

    bias = initializers[bias_name].astype(np.float64)
    bias_scale = input_scale * weight_scale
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
        "scale": bias_scale,
        "zero_point": 0,
    }

def export_biases(model, initializers, quantization, output_dir, parameters):
    producers = get_producer_map(model)
    for node in model.graph.node:
        if node.op_type not in {"Conv", "Gemm"} or len(node.input) < 3 or not node.input[2]:
            continue

        input_name, input_quantization = resolve_quantized_source(node.input[0], producers)
        weight_name, weight_quantization = resolve_quantized_source(node.input[1], producers)
        bias_name = resolve_hardware_source(node.input[2], producers)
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

        scale = scalar_value(scale_array)
        zero_point = scalar_value(zero_point_array)
        if zero_point_array.dtype == np.int8:
            q_min, q_max, bits = -128, 127, 8
        elif zero_point_array.dtype == np.uint8:
            q_min, q_max, bits = 0, 255, 8
        else:
            continue

        quantized = np.round(array.astype(np.float64) / scale) + zero_point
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
        }
        print(f"Exported quantized parameter: {data_name} -> {filename}")
    return parameters
