"""ONNX graph lookup, traversal, and metadata helpers."""

import numpy as np
import onnx
from onnx import helper, numpy_helper

def convert_attribute(value):
    if isinstance(value, bytes):
        return value.decode("utf-8")
    if isinstance(value, np.ndarray):
        return value.tolist()
    if isinstance(value, np.generic):
        return value.item()
    if isinstance(value, onnx.TensorProto):
        return numpy_helper.to_array(value).tolist()
    if isinstance(value, (list, tuple)):
        return [convert_attribute(item) for item in value]
    return value

def extract_attributes(node):
    return {
        attribute.name: convert_attribute(helper.get_attribute_value(attribute))
        for attribute in node.attribute
    }

def scalar_value(array):
    return np.asarray(array).reshape(-1)[0].item()

def get_shape(value_info):
    tensor_type = value_info.type.tensor_type
    if not tensor_type.HasField("shape"):
        return []

    shape = []
    for dim in tensor_type.shape.dim:
        if dim.HasField("dim_value"):
            shape.append(dim.dim_value)
        elif dim.HasField("dim_param"):
            shape.append(dim.dim_param)
        else:
            shape.append(None)
    return shape

def get_dtype(value_info):
    return helper.tensor_dtype_to_string(value_info.type.tensor_type.elem_type)

def get_initializer_map(model):
    return {
        initializer.name: numpy_helper.to_array(initializer)
        for initializer in model.graph.initializer
    }

def get_identity_map(model):
    return {
        node.output[0]: node.input[0]
        for node in model.graph.node
        if node.op_type == "Identity" and len(node.input) == 1 and len(node.output) == 1
    }

def get_producer_map(model):
    return {
        output: node
        for node in model.graph.node
        for output in node.output
    }

def get_consumer_map(model):
    consumers = {}
    for node in model.graph.node:
        for input_name in node.input:
            consumers.setdefault(input_name, []).append(node)
    return consumers

def resolve_initializer(name, initializers, identities):
    visited = set()
    while name not in initializers:
        if name in visited or name not in identities:
            return None
        visited.add(name)
        name = identities[name]
    return initializers[name]

def resolve_qdq_source(name, producers):
    """Trace backwards through Q/DQ and Identity nodes to the quantized tensor."""
    visited = set()
    while name in producers:
        if name in visited:
            break
        visited.add(name)
        node = producers[name]
        if node.op_type == "DequantizeLinear":
            name = node.input[0]
            continue
        if node.op_type == "QuantizeLinear":
            return node.input[0]
        if node.op_type == "Identity" and len(node.input) == 1:
            name = node.input[0]
            continue
        break
    return name

def resolve_quantized_source(name, producers):
    """Return the hardware source and nearest quantization-metadata source.

    Back-to-back fake-quantizers can produce Q/DQ(Q/DQ(tensor)). The nearest
    QuantizeLinear input owns the format consumed by the operator, while the
    fully unwrapped tensor identifies the preceding hardware node.
    """
    quantization_source = None
    visited = set()
    while name in producers:
        if name in visited:
            raise ValueError(f"Cycle while resolving quantized tensor '{name}'")
        visited.add(name)
        node = producers[name]
        if node.op_type == "DequantizeLinear":
            name = node.input[0]
            continue
        if node.op_type == "QuantizeLinear":
            name = node.input[0]
            if quantization_source is None:
                quantization_source = name
            continue
        if node.op_type == "Identity" and len(node.input) == 1:
            name = node.input[0]
            continue
        break
    return name, quantization_source or name

def resolve_hardware_source(name, producers):
    return resolve_quantized_source(name, producers)[0]

def resolve_output_tensor(name, producers, quantization):
    name = resolve_qdq_source(name, producers)
    visited = set()
    while name not in quantization:
        if name in visited:
            raise ValueError(f"Cycle while resolving output tensor '{name}'")
        visited.add(name)
        producer = producers.get(name)
        if producer is None:
            raise KeyError(f"Could not resolve quantized output tensor '{name}'")
        if producer.op_type not in {"Reshape", "Flatten"}:
            raise KeyError(f"Output tensor '{name}' has no quantization information and is produced by "
                           f"unsupported '{producer.op_type}'")
        name = resolve_qdq_source(producer.input[0], producers)
    return name

def resolve_layer_output(node, consumers, quantization):
    """Find a Conv/Gemm quantized output and optionally fuse its following ReLU."""
    output_name = node.output[0]
    activation = None
    output_consumers = consumers.get(output_name, [])
    if len(output_consumers) == 1 and output_consumers[0].op_type == "Relu":
        output_name = output_consumers[0].output[0]
        activation = "relu"
    if output_name not in quantization:
        raise KeyError(f"Could not find output quantization for '{node.name}' using tensor '{output_name}'")
    return output_name, activation, quantization[output_name]

def extract_inputs(model):
    initializer_names = {initializer.name for initializer in model.graph.initializer}
    return [{"name": value.name, "shape": get_shape(value), "type": get_dtype(value)}
            for value in model.graph.input if value.name not in initializer_names]

def extract_outputs(model):
    return [{"name": value.name, "shape": get_shape(value), "type": get_dtype(value)}
            for value in model.graph.output]

def resolve_static_tensor(name, model):
    values = get_initializer_map(model)
    for node in model.graph.node:
        attributes = extract_attributes(node) if node.op_type == "Constant" else {}
        if "value" in attributes:
            values[node.output[0]] = np.asarray(attributes["value"])
    return resolve_initializer(name, values, get_identity_map(model))