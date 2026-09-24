"""Activation operator descriptions."""

import numpy as np

from ..graph import extract_attributes, resolve_qdq_source
from ..quantization import make_quantization_description


ACTIVATION_TYPES = ("Relu", "LeakyRelu", "Sigmoid", "Tanh", "Softmax")


def _ensure_softmax_output_quantization(node, context, input_name):
    output_name = node.output[0]
    if output_name in context.quantization:
        return

    input_quantization = context.quantization.get(input_name)
    if input_quantization is None:
        return

    dtype = np.dtype(input_quantization["type"])
    if not np.issubdtype(dtype, np.integer):
        return

    # Softmax probabilities are in [0, 1]. If the exported graph ends at the
    # float Softmax output, use the full positive range of the existing integer
    # type while retaining zero as an exact value. QDQ metadata wins when present.
    positive_maximum = int(np.iinfo(dtype).max)
    context.quantization[output_name] = {
        "scale": 1.0 / positive_maximum,
        "zero_point": 0,
        "type": str(dtype),
    }


def extract_activation(node, context):
    input_name = resolve_qdq_source(node.input[0], context.producers)
    attributes = extract_attributes(node)
    if node.op_type == "Softmax":
        attributes.setdefault("axis", -1)
        _ensure_softmax_output_quantization(node, context, input_name)
    return {
        "name": node.name,
        "type": node.op_type,
        "input": make_quantization_description(input_name, context.quantization),
        "output": make_quantization_description(node.output[0], context.quantization),
        "attributes": attributes,
    }
