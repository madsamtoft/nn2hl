"""Registry and graph-level orchestration for hardware operator extraction."""

from .activations import ACTIVATION_TYPES, extract_activation
from .context import ExtractionContext
from .elementwise import extract_add
from .layers import extract_layer
from .pooling import extract_max_pool
from .shapes import extract_flatten, extract_reshape
from ..graph import extract_inputs, get_consumer_map, get_producer_map, resolve_hardware_source

IGNORED_OPERATOR_TYPES = {"Identity", "Constant", "QuantizeLinear", "DequantizeLinear"}

OPERATOR_EXTRACTORS = {
    **{operator: extract_activation for operator in ACTIVATION_TYPES},
    "Add": extract_add,
    "Conv": extract_layer,
    "Flatten": extract_flatten,
    "Gemm": extract_layer,
    "MaxPool": extract_max_pool,
    "Reshape": extract_reshape,
}

def _tensor_name(value):
    return value["tensor"] if isinstance(value, dict) else value

def _input_tensors(node):
    values = node.get("inputs")
    if values is None:
        values = [node["input"]]
    return [_tensor_name(value) for value in values]

def validate_connections(model, nodes):
    available = {item["name"] for item in extract_inputs(model)}
    for node in nodes:
        for source in _input_tensors(node):
            if source not in available:
                raise ValueError(f"Disconnected input '{source}' at '{node['name']}'")
        available.add(_tensor_name(node["output"]))

    producers = get_producer_map(model)
    for output in model.graph.output:
        source = resolve_hardware_source(output.name, producers)
        if source not in available:
            raise ValueError(f"Unresolved graph output '{output.name}' from '{source}'")

def extract_hardware_nodes(model, quantization, parameters):
    producers = get_producer_map(model)
    consumers = get_consumer_map(model)
    context = ExtractionContext(model, producers, consumers, quantization, parameters)
    fused_relus = {
        consumers[node.output[0]][0].output[0]
        for node in model.graph.node
        if node.op_type in {"Conv", "Gemm", "Add"}
        and len(consumers.get(node.output[0], [])) == 1
        and consumers[node.output[0]][0].op_type == "Relu"
    }

    nodes = []
    for node in model.graph.node:
        if node.op_type in IGNORED_OPERATOR_TYPES:
            continue
        if node.op_type == "Relu" and node.output[0] in fused_relus:
            continue

        extractor = OPERATOR_EXTRACTORS.get(node.op_type)
        if extractor is None:
            raise ValueError(f"Unsupported ONNX operator '{node.op_type}' at '{node.name}'")

        description = extractor(node, context)
        nodes.append({"index": len(nodes), **description})

    validate_connections(model, nodes)
    return nodes

__all__ = [
    "IGNORED_OPERATOR_TYPES",
    "OPERATOR_EXTRACTORS",
    "extract_hardware_nodes",
    "validate_connections",
]