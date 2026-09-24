"""Pooling operator descriptions."""

from ..graph import extract_attributes
from ..quantization import make_input_quantization_description, make_quantization_description


def extract_max_pool(node, context):
    if len(node.output) > 1 and node.output[1]:
        raise ValueError(f"MaxPool '{node.name}' with indices output is not supported")

    input_quantization = make_input_quantization_description(
        node.input[0], context.producers, context.quantization
    )
    attributes = extract_attributes(node)
    if "kernel_shape" not in attributes:
        raise ValueError(f"MaxPool '{node.name}' is missing kernel_shape")

    rank = len(attributes["kernel_shape"])
    attributes.setdefault("strides", [1] * rank)
    attributes.setdefault("pads", [0] * (2 * rank))
    attributes.setdefault("dilations", [1] * rank)
    attributes.setdefault("ceil_mode", 0)
    attributes.setdefault("storage_order", 0)
    if node.output[0] not in context.quantization:
        # MaxPool only selects existing values, so it can preserve the input format.
        context.quantization[node.output[0]] = {
            key: input_quantization[key]
            for key in ("scale", "zero_point", "type")
        }
    return {
        "name": node.name,
        "type": "MaxPool",
        "input": input_quantization,
        "output": make_quantization_description(node.output[0], context.quantization),
        "attributes": attributes,
    }
