"""Multi-input elementwise operator descriptions."""

from ..graph import extract_attributes
from ..quantization import make_input_quantization_description, make_quantization_description


def extract_add(node, context):
    if len(node.input) != 2:
        raise ValueError(f"Add '{node.name}' requires exactly two inputs")

    inputs = [
        make_input_quantization_description(name, context.producers, context.quantization)
        for name in node.input
    ]
    output_name = node.output[0]
    activation = None
    output_consumers = context.consumers.get(output_name, [])
    if len(output_consumers) == 1 and output_consumers[0].op_type == "Relu":
        output_name = output_consumers[0].output[0]
        activation = "relu"
    return {
        "name": node.name,
        "type": "Add",
        "inputs": inputs,
        "activation": activation,
        "output": make_quantization_description(output_name, context.quantization),
        "attributes": extract_attributes(node),
    }
