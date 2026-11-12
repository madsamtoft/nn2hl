import re

def get_node_tensor(node, field):
    value = node.get(field)
    if isinstance(value, str): return value
    if isinstance(value, dict): return value.get("tensor")
    return None

def order_nodes(model_json):
    remaining = list(model_json["nodes"])
    available = {model_input["name"] for model_input in model_json["inputs"]}
    ordered = []
    while remaining:
        ready = [node for node in remaining if all(t in available for t in
                 ([v["tensor"] for v in node["inputs"]] if node["type"] == "Add"
                  else [get_node_tensor(node, "input")]))]
        if not ready:
            raise ValueError("Could not resolve source model graph")
        for node in ready:
            ordered.append(node)
            available.add(get_node_tensor(node, "output"))
        remaining = [node for node in remaining if node not in ready]
    return ordered

def expand_nodes(model_json):
    nodes = []
    for node in model_json["nodes"]:
        name = node["name"]
        if node["type"] == "Add":
            nodes.append({"name": name, "type": "Add", "input_tensor": node["inputs"][0]["tensor"],
                          "skip_tensor": node["inputs"][1]["tensor"],
                          "output_tensor": get_node_tensor(node, "output"), "source": node})
            continue
        input_tensor = get_node_tensor(node, "input",)
        output_tensor = get_node_tensor(node, "output",)
        if node["type"] == "Requantize":
            nodes.append({"name": name, "type": "Requantize", "input_tensor": input_tensor,
                          "output_tensor": output_tensor, "source": node})
            continue
        activation = node.get("activation")
        requantization = node.get("requantization")
        has_post_processing = (activation is not None or requantization is not None)
        current_tensor = (f"{name}_accumulator" if has_post_processing else output_tensor)
        nodes.append({
            "name": name,
            "type": node["type"],
            "input_tensor": input_tensor,
            "output_tensor": current_tensor,
            "source": node,
        })

        if activation is not None:
            activation_type = canonical_node_type(activation)
            activation_output = (f"{name}_{activation_type}" if requantization is not None else output_tensor)
            nodes.append({
                "name": f"{name}/{activation_type}",
                "type": activation_type,
                "input_tensor": current_tensor,
                "output_tensor": activation_output,
                "source": node,
            })
            current_tensor = activation_output

        if requantization is not None:
            nodes.append({
                "name": f"{name}/Requantize",
                "type": "Requantize",
                "input_tensor": current_tensor,
                "output_tensor": output_tensor,
                "source": node,
            })
    return nodes

def node_directory(output_directory, name):
    name = re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("_")
    return output_directory / "nodes" / name

def write_node_reference(output_directory, name, test_index, input_values, output_values):
    from .io import write_hex
    directory = node_directory(output_directory, name)
    write_hex(directory / f"input_{test_index:03d}.hex", input_values)
    write_hex(directory / f"output_{test_index:03d}.hex", output_values,)

def strip_batch(values):
    if values.ndim > 0 and values.shape[0] == 1: return values[0]
    else: return values

def generate_node_references(model_json, parameters, quantized_tensors, output_directory, test_index, config):
    from .operators import NODE_HANDLERS, add_reference
    input_name = model_json["inputs"][0]["name"]
    values = {input_name: strip_batch(quantized_tensors[input_name])}

    for node in expand_nodes({**model_json, "nodes": order_nodes(model_json)}):
        input_tensor = node["input_tensor"]
        if input_tensor not in values:
            raise ValueError(f"No value available for node '{node['name']}' ", f"input tensor '{input_tensor}'")

        handler = NODE_HANDLERS.get(node["type"].lower())
        if node["type"] == "Add":
            handler = lambda inputs, n, params, cfg: add_reference(inputs, values[n["skip_tensor"]], n, cfg)
        if handler is None: raise ValueError(f"Unsupported node type: {node['type']}")

        input_values = values[input_tensor]
        output_values = handler(input_values, node, parameters, config)
        values[node["output_tensor"]] = output_values

        write_node_reference(output_directory, node["name"], test_index, input_values, output_values)

    return values

def canonical_node_type(node_type):
    names = {
        "conv": "Conv",
        "linear": "Linear",
        "flatten": "Flatten",
        "maxpool": "MaxPool",
        "reshape": "Reshape",
        "relu": "ReLU",
        "softmax": "Softmax",
        "tanh": "Tanh",
        "requantize": "Requantize",
    }

    return names.get(
        node_type.lower(),
        node_type,
    )
