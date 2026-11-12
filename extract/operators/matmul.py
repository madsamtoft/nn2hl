"""Constant projections and two-runtime-operand ONNX MatMul descriptions."""

import numpy as np

from ..graph import get_initializer_map, resolve_hardware_source, resolve_layer_output
from ..quantization import make_input_quantization_description, make_quantization_description


def projection_bias(node, producers, consumers, initializers):
    """Recognize the unfused bias Add emitted for rank > 2 nn.Linear."""
    if resolve_hardware_source(node.input[1], producers) not in initializers:
        return node, None
    users = consumers.get(node.output[0], [])
    if len(users) == 1 and users[0].op_type == 'Add':
        add = users[0]
        other = next((name for name in add.input if name != node.output[0]), None)
        if other is not None:
            name = resolve_hardware_source(other, producers)
            if name in initializers and initializers[name].ndim == 1:
                return add, name
    return node, None


def extract_matmul(node, context):
    if len(node.input) != 2:
        raise ValueError(f"MatMul at '{node.name}' requires exactly two operands")
    weight_name = resolve_hardware_source(node.input[1], context.producers)
    initializers = get_initializer_map(context.model)
    if weight_name not in initializers:
        inputs = [make_input_quantization_description(name, context.producers, context.quantization)
                  for name in node.input]
        output_name, activation, _ = resolve_layer_output(node, context.consumers, context.quantization)
        output = make_quantization_description(output_name, context.quantization)
        scale = inputs[0]['scale'] * inputs[1]['scale']
        return {
            'name': node.name, 'type': 'MatMul', 'inputs': inputs,
            'activation': activation,
            'accumulator': {'type': 'int32', 'bits': 32, 'signed': True, 'scale': scale},
            'requantization': {'scale': scale / output['scale']},
            'output': output, 'attributes': {},
        }
    if initializers[weight_name].ndim != 2:
        raise ValueError(f"MatMul at '{node.name}' requires a rank-2 [IF,OF] weight")
    input_quant = make_input_quantization_description(node.input[0], context.producers, context.quantization)
    weight_quant = make_input_quantization_description(node.input[1], context.producers, context.quantization)
    if weight_name not in context.parameters:
        raise ValueError(f"MatMul at '{node.name}' requires a quantized constant weight '{weight_name}'")
    terminal, bias = projection_bias(node, context.producers, context.consumers, initializers)
    output_name, activation, _ = resolve_layer_output(terminal, context.consumers, context.quantization)
    output_quant = make_quantization_description(output_name, context.quantization)
    accumulator_scale = np.asarray(input_quant['scale']) * weight_quant['scale']
    return {
        'name': node.name, 'type': 'MatMul', 'input': input_quant,
        'weight': {'name': weight_name, **context.parameters[weight_name]},
        **({'bias': {'name': bias, **context.parameters[bias]}} if bias is not None else {}),
        'accumulator': {'type': 'int32', 'bits': 32, 'signed': True, 'scale': accumulator_scale.tolist()},
        'activation': activation,
        'requantization': {'scale': (accumulator_scale / output_quant['scale']).tolist()},
        'output': output_quant, 'attributes': {},
    }
