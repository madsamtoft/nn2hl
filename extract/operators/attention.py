"""Extraction descriptions for attention layout, scaling and normalization."""

import numpy as np

from ..graph import extract_attributes, resolve_static_tensor, resolve_hardware_source
from ..quantization import make_input_quantization_description, make_quantization_description


def extract_transpose(node, context):
    return {
        'name': node.name, 'type': 'Transpose',
        'input': make_input_quantization_description(node.input[0], context.producers, context.quantization),
        'output': {'tensor': node.output[0]},
        # An absent perm means reverse all axes, per ONNX; keep it absent.
        'attributes': extract_attributes(node),
    }


def extract_mul(node, context):
    constants = [resolve_static_tensor(name, context.model) for name in node.input]
    indices = [i for i, value in enumerate(constants) if value is not None]
    if len(indices) != 1 or constants[indices[0]].size != 1:
        raise ValueError(f"Mul '{node.name}' requires one static scalar operand")
    index = indices[0]
    value = float(constants[index].item())
    if not np.isfinite(value):
        raise ValueError(f"Mul '{node.name}' requires a finite scalar")
    return {
        'name': node.name, 'type': 'Mul',
        'input': make_input_quantization_description(node.input[1-index], context.producers, context.quantization),
        'output': make_quantization_description(node.output[0], context.quantization),
        'attributes': {'value': value},
    }


def extract_layer_norm(node, context):
    attributes = {'axis': -1, 'epsilon': 1e-5, 'stash_type': 1, **extract_attributes(node)}
    affine = {}
    for index, key in ((1, 'scale'), (2, 'bias')):
        if len(node.input) <= index or not node.input[index]:
            continue
        value = resolve_static_tensor(node.input[index], context.model)
        if value is None:
            raise ValueError(f"LayerNormalization '{node.name}' requires static affine {key}")
        affine[key] = {'name': resolve_hardware_source(node.input[index], context.producers),
                       'shape': list(value.shape), 'type': str(value.dtype), 'values': value.tolist()}
    if any(context.consumers.get(name) for name in node.output[1:]):
        raise ValueError(f"LayerNormalization '{node.name}' auxiliary outputs are unsupported")
    return {
        'name': node.name, 'type': 'LayerNormalization',
        'input': make_input_quantization_description(node.input[0], context.producers, context.quantization),
        'output': make_quantization_description(node.output[0], context.quantization),
        'affine': affine, 'attributes': attributes,
    }
