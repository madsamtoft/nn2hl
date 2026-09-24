"""Pooling operator descriptions."""

from ..graph import extract_attributes, resolve_qdq_source
from ..quantization import make_quantization_description


def extract_max_pool(node, context):
    if len(node.output) > 1 and node.output[1]:
        raise ValueError(f"MaxPool '{node.name}' with indices output is not supported")

    input_name = resolve_qdq_source(node.input[0], context.producers)
    attributes = extract_attributes(node)
    if "kernel_shape" not in attributes:
        raise ValueError(f"MaxPool '{node.name}' is missing kernel_shape")

    rank = len(attributes["kernel_shape"])
    attributes.setdefault("strides", [1] * rank)
    attributes.setdefault("pads", [0] * (2 * rank))
    attributes.setdefault("dilations", [1] * rank)
    attributes.setdefault("ceil_mode", 0)
    attributes.setdefault("storage_order", 0)
    if node.output[0] not in context.quantization and input_name in context.quantization:
        # MaxPool only selects existing values, so it can preserve the input format.
        context.quantization[node.output[0]] = dict(context.quantization[input_name])
    return {
        "name": node.name,
        "type": "MaxPool",
        "input": make_quantization_description(input_name, context.quantization),
        "output": make_quantization_description(node.output[0], context.quantization),
        "attributes": attributes,
    }
