import numpy as np

from .onnx_reference import requantize_reference, tanh_reference

def relu_reference(values, node, parameters):
    return np.maximum(values, 0).astype(values.dtype)

def flatten_reference(values, node, parameters):
    return values.reshape(-1)

def reshape_reference(values, node, parameters):
    return values.reshape(node["source"]["shape"])

def conv_reference(values, node, parameters):
    source = node["source"]

    if values.ndim == 4:
        values = values[0]

    weights = parameters[source["weight"]["name"]].astype(np.int64)
    bias = parameters[source["bias"]["name"]].reshape(-1).astype(np.int64)

    attributes = source["attributes"]

    stride_h, stride_w = attributes.get("strides", [1, 1])
    pad_top, pad_left, pad_bottom, pad_right = attributes.get("pads", [0, 0, 0, 0])
    dilation_h, dilation_w = attributes.get("dilations", [1, 1])

    if attributes.get("group", 1) != 1:
        raise ValueError("Conv reference currently supports group=1")

    values = values.astype(np.int64)
    in_channels, input_height, input_width = values.shape
    out_channels, weight_channels, kernel_height, kernel_width = weights.shape

    if weight_channels != in_channels:
        raise ValueError(f"Conv '{source['name']}' expects {weight_channels} input channels, ", f"got {in_channels}")

    effective_kernel_height = dilation_h * (kernel_height - 1) + 1
    effective_kernel_width = dilation_w * (kernel_width - 1) + 1

    output_height = (input_height + pad_top + pad_bottom - effective_kernel_height) // stride_h + 1
    output_width = (input_width + pad_left + pad_right - effective_kernel_width) // stride_w + 1

    padded = np.pad(values, ((0, 0), (pad_top, pad_bottom), (pad_left, pad_right)))
    output = np.zeros((out_channels, output_height, output_width), dtype=np.int64)
    for oc in range(out_channels):
        for oh in range(output_height):
            for ow in range(output_width):
                accumulator = int(bias[oc])
                for ic in range(in_channels):
                    for kh in range(kernel_height):
                        for kw in range(kernel_width):
                            ih = oh * stride_h + kh * dilation_h
                            iw = ow * stride_w + kw * dilation_w
                            accumulator += (int(padded[ic, ih, iw]) * int(weights[oc, ic, kh, kw]))

                output[oc, oh, ow] = accumulator

    return output.astype(np.int32)

def linear_reference(values, node, parameters):
    source = node["source"]
    values = values.reshape(-1).astype(np.int64)
    weights = parameters[source["weight"]["name"]].astype(np.int64)
    bias = parameters[source["bias"]["name"]].reshape(-1).astype(np.int64)

    if weights.ndim != 2:
        raise ValueError(f"Linear '{source['name']}' expects [OF,IF] weights, ", f"got {weights.shape}")

    if values.size != weights.shape[1]:
        raise ValueError(f"Linear '{source['name']}' expects {weights.shape[1]} inputs, ", f"got {values.size}")

    return (weights @ values + bias).astype(np.int32)

def requantize_node_reference(values, node, parameters):
    source = node["source"]
    return requantize_reference(values, source["requantization"]["scale"], source["output"]["zero_point"])

def tanh_node_reference(values, node, parameters):
    source = node["source"]
    return tanh_reference(values, source["input"], source["output"])

NODE_HANDLERS = {
    "conv": conv_reference,
    "linear": linear_reference,
    "relu": relu_reference,
    "flatten": flatten_reference,
    "reshape": reshape_reference,
    "requantize": requantize_node_reference,
    "tanh": tanh_node_reference,
}
