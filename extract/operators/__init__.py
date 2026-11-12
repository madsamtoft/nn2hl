"""Registry and graph-level orchestration for hardware operator extraction."""

from .activations import ACTIVATION_TYPES, extract_activation
from .context import ExtractionContext
from .elementwise import extract_add
from .layers import extract_layer
from .matmul import extract_matmul, projection_bias
from .attention import extract_layer_norm, extract_mul, extract_transpose
from .pooling import extract_max_pool
from .shapes import extract_flatten, extract_reshape
from ..graph import extract_inputs, get_consumer_map, get_producer_map, get_initializer_map, resolve_hardware_source
from ..quantization import make_quantization_description, quantization_parameters

IGNORED_OPERATOR_TYPES = {"Identity", "Constant", "QuantizeLinear", "DequantizeLinear"}

OPERATOR_EXTRACTORS = {
    **{operator: extract_activation for operator in ACTIVATION_TYPES},
    "Add": extract_add,
    "Conv": extract_layer,
    "Flatten": extract_flatten,
    "Gemm": extract_layer,
    "MaxPool": extract_max_pool,
    "Reshape": extract_reshape,
    "MatMul": extract_matmul,
    "Transpose": extract_transpose,
    "Mul": extract_mul,
    "LayerNormalization": extract_layer_norm,
}

def _tensor_name(value):
    return value["tensor"] if isinstance(value, dict) else value

def _input_tensors(node):
    values = node.get("inputs")
    if values is None:
        values = [node["input"]]
    return [_tensor_name(value) for value in values]

def validate_connections(model, nodes, aliases=None):
    available = {item["name"] for item in extract_inputs(model)}
    for node in nodes:
        for source in _input_tensors(node):
            if source not in available:
                raise ValueError(f"Disconnected input '{source}' at '{node['name']}'")
        available.add(_tensor_name(node["output"]))

    producers = get_producer_map(model)
    for output in model.graph.output:
        source = (aliases or {}).get(output.name, resolve_hardware_source(output.name, producers))
        if source not in available:
            raise ValueError(f"Unresolved graph output '{output.name}' from '{source}'")

def extract_hardware_nodes(model, quantization, parameters, output_aliases=None):
    producers = get_producer_map(model)
    consumers = get_consumer_map(model)
    context = ExtractionContext(model, producers, consumers, quantization, parameters)
    initializers = get_initializer_map(model)
    fused_biases = {terminal.output[0] for node in model.graph.node if node.op_type == "MatMul"
                    for terminal, bias in [projection_bias(node, producers, consumers, initializers)]
                    if bias is not None}
    fused_relus = {
        consumers[node.output[0]][0].output[0]
        for node in model.graph.node
        if node.op_type in {"Conv", "Gemm", "MatMul", "Add"}
        and len(consumers.get(node.output[0], [])) == 1
        and consumers[node.output[0]][0].op_type == "Relu"
    }

    # Hardware tensors carry integer formats, including through shape-only nodes.
    # Track each Q/DQ in order: collapsing several conversions loses rounding.
    aliases = {item["name"]: item["name"] for item in extract_inputs(model)}
    formats = {name: dict(quantization[name]) for name in aliases}
    nodes = []
    for node in model.graph.node:
        if node.op_type in {"Identity", "DequantizeLinear"}:
            if node.input[0] in aliases:
                aliases[node.output[0]] = aliases[node.input[0]]
            continue
        if node.op_type == "QuantizeLinear" and node.input[0] in aliases:
            source = aliases[node.input[0]]
            target = quantization_parameters(node, model)
            if formats[source] == target:
                aliases[node.output[0]] = source
                continue
            if formats[source]["type"] != "int8" or target["type"] != "int8":
                raise ValueError(f"Requantization at '{node.name}' currently requires signed INT8")
            output = node.output[0]
            formats[output] = target
            nodes.append({
                "index": len(nodes),
                "name": node.name or output,
                "type": "Requantize",
                "input": make_quantization_description(source, formats),
                "output": make_quantization_description(output, formats),
                "requantization": {"scale": formats[source]["scale"] / target["scale"]},
            })
            aliases[output] = output
            continue
        if node.op_type in IGNORED_OPERATOR_TYPES:
            continue
        if node.op_type == "Relu" and node.output[0] in fused_relus:
            continue
        if node.op_type == "Add" and node.output[0] in fused_biases:
            continue

        extractor = OPERATOR_EXTRACTORS.get(node.op_type)
        if extractor is None:
            raise ValueError(f"Unsupported ONNX operator '{node.op_type}' at '{node.name}'")

        description = extractor(node, context)
        input_alias = aliases.get(node.input[0])
        if node.op_type == "Mul":
            input_alias = next(aliases[name] for name in node.input if name in aliases)
        if "inputs" in description:
            description["inputs"] = [make_quantization_description(aliases[name], formats)
                                     for name in node.input]
        elif input_alias is not None:
            description["input"] = (make_quantization_description(input_alias, formats)
                                    if isinstance(description["input"], dict) else input_alias)
        output = _tensor_name(description["output"])
        if node.op_type in {"Flatten", "Reshape", "MaxPool", "Relu", "Transpose"}:
            formats[output] = dict(formats[input_alias])
            if isinstance(description["output"], dict):
                description["output"] = make_quantization_description(output, formats)
        else:
            formats[output] = {key: description["output"][key] for key in ("scale", "zero_point", "type")}
        aliases[output] = output
        nodes.append({"index": len(nodes), **description})

    # Publish physical formats rather than the desired format of a later Q node.
    quantization.update(formats)
    if output_aliases is not None:
        output_aliases.update(aliases)
    validate_connections(model, nodes, aliases)
    return nodes

__all__ = [
    "IGNORED_OPERATOR_TYPES",
    "OPERATOR_EXTRACTORS",
    "extract_hardware_nodes",
    "validate_connections",
]
