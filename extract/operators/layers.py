"""Parameterized Conv and Gemm operator descriptions."""

from ..graph import extract_attributes, resolve_hardware_source, resolve_layer_output
from ..quantization import make_input_quantization_description, make_quantization_description
from ..parameters import matmul_parameter_names, matmul_weight_source

def extract_layer(node, context):
    if len(node.input) < 2:
        raise ValueError(f"Missing layer inputs at '{node.name}'")

    input_quant = make_input_quantization_description(
        node.input[0], context.producers, context.quantization
    )
    weight_quant = make_input_quantization_description(
        node.input[1], context.producers, context.quantization
    )
    weight_name = weight_quant["tensor"]
    bias_name = (
        resolve_hardware_source(node.input[2], context.producers)
        if len(node.input) >= 3 and node.input[2]
        else None
    )
    output_name, activation, _ = resolve_layer_output(
        node, context.consumers, context.quantization
    )
    output_quant = make_quantization_description(output_name, context.quantization)
    accumulator_scale = input_quant["scale"] * weight_quant["scale"]

    return {
        "name": node.name,
        "type": "Linear" if node.op_type == "Gemm" else "Conv",
        "input": input_quant,
        "weight": {"name": weight_name, **context.parameters[weight_name]},
        "bias": (
            {"name": bias_name, **context.parameters[bias_name]}
            if bias_name is not None and bias_name in context.parameters
            else None
        ),
        "accumulator": {
            "type": "int32",
            "bits": 32,
            "signed": True,
            "scale": accumulator_scale,
        },
        "activation": activation,
        "requantization": {"scale": accumulator_scale / output_quant["scale"]},
        "output": output_quant,
        "attributes": extract_attributes(node),
    }

def extract_matmul(node, context):
    matmul_weight_source(node, context.model, context.producers)
    description = extract_layer(node, context)
    weight_name, bias_name = matmul_parameter_names(node)
    description.update({
        "type": "Linear",
        "weight": {"name": weight_name, **context.parameters[weight_name]},
        "bias": {"name": bias_name, **context.parameters[bias_name]},
        # We serialize [OF,IF] once. ModelLoader consumes that layout directly.
        "attributes": {"alpha": 1.0, "beta": 1.0, "transB": 1},
    })
    return description
