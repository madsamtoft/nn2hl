"""Shape-only operator descriptions."""

import numpy as np

from ..graph import extract_attributes, resolve_qdq_source, resolve_static_tensor


def extract_reshape(node, context):
    shape = resolve_static_tensor(node.input[1], context.model)
    if shape is None or shape.ndim != 1 or not np.issubdtype(shape.dtype, np.integer):
        raise ValueError(f"Reshape '{node.name}' requires a static integer target shape")

    input_name = resolve_qdq_source(node.input[0], context.producers)
    output_name = node.output[0]
    if input_name in context.quantization:
        context.quantization[output_name] = dict(context.quantization[input_name])

    attributes = extract_attributes(node)
    attributes.setdefault("allowzero", 0)
    return {
        "name": node.name,
        "type": "Reshape",
        "input": input_name,
        "output": output_name,
        "shape": shape.tolist(),
        "attributes": attributes,
    }


def extract_flatten(node, context):
    return {
        "name": node.name,
        "type": "Flatten",
        "input": resolve_qdq_source(node.input[0], context.producers),
        "output": node.output[0],
        "attributes": extract_attributes(node),
    }
