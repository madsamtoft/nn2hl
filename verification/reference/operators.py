import numpy as np

from .onnx_reference import requantize_reference, tanh_reference

def add_reference(primary, skip, node, config):
    """Quantized Add: center, scale, widen/sum, then one ties-even rounding."""
    source = node["source"]
    left, right = source["inputs"]
    output = source["output"]
    if primary.shape != skip.shape:
        raise ValueError("Add operands must have equal shapes")
    for spec in (left, right, output):
        if not spec["signed"] or spec["bits"] not in (8, 16, 32) or spec["type"] != f'int{spec["bits"]}':
            raise ValueError("Add requires signed INT8/16/32 formats")
        if not np.isfinite(spec["scale"]) or spec["scale"] <= 0:
            raise ValueError("Add scale must be finite and positive")
        if not -(1 << (spec["bits"] - 1)) <= spec["zero_point"] < (1 << (spec["bits"] - 1)):
            raise ValueError("Add zero point is out of range")
    fractional_bits = config["requantize_fractional_bits"]
    if not 2 <= fractional_bits <= 52:
        raise ValueError("Unsupported Add fixed-point precision")
    fixed_one = 1 << fractional_bits
    multipliers = [int(np.floor(s["scale"] / output["scale"] * fixed_one + 0.5)) for s in (left, right)]
    if any(m <= 0 or m >= (1 << 63) - 1 for m in multipliers):
        raise ValueError("Add ratio is outside the supported fixed-point range")
    # Python integers keep the widened sum exact, including INT32 operands.
    total = ((primary.astype(object) - left["zero_point"]) * multipliers[0] +
             (skip.astype(object) - right["zero_point"]) * multipliers[1])
    integer = total // fixed_one
    remainder = total % fixed_one
    rounded = integer + ((remainder > fixed_one // 2) |
                         ((remainder == fixed_one // 2) & (integer % 2 != 0)))
    shifted = rounded + output["zero_point"]
    lower = -(1 << (output["bits"] - 1))
    activation = source.get("activation")
    if activation is not None:
        if activation.lower() != "relu":
            raise ValueError(f"Unsupported Add activation: {activation}")
        lower = output["zero_point"]
    return np.clip(shifted, lower, (1 << (output["bits"] - 1)) - 1).astype(f'int{output["bits"]}')

def relu_reference(values, node, parameters, config):
    return np.maximum(values, 0).astype(values.dtype)

def flatten_reference(values, node, parameters, config):
    return values.reshape(-1)

def reshape_reference(values, node, parameters, config):
    return values.reshape(node["source"]["shape"])

def conv_reference(values, node, parameters, config):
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

def linear_reference(values, node, parameters, config):
    source = node["source"]
    values = values.reshape(-1).astype(np.int64)
    weights = parameters[source["weight"]["name"]].astype(np.int64)
    bias = parameters[source["bias"]["name"]].reshape(-1).astype(np.int64)

    if weights.ndim != 2:
        raise ValueError(f"Linear '{source['name']}' expects [OF,IF] weights, ", f"got {weights.shape}")

    if values.size != weights.shape[1]:
        raise ValueError(f"Linear '{source['name']}' expects {weights.shape[1]} inputs, ", f"got {values.size}")

    return (weights @ values + bias).astype(np.int32)

def maxpool_reference(values, node, parameters, config):
    source = node["source"]

    if values.ndim == 4:
        values = values[0]

    attributes = source["attributes"]

    kernel_height, kernel_width = attributes["kernel_shape"]
    stride_h, stride_w = attributes.get("strides", [1, 1])
    pad_top, pad_left, pad_bottom, pad_right = attributes.get("pads", [0, 0, 0, 0],)

    if values.ndim != 3:
        raise ValueError(f"MaxPool '{source['name']}' expects input shape [C,H,W], "
                         f"got {values.shape}")

    channels, input_height, input_width = values.shape

    output_height = (input_height + pad_top + pad_bottom - kernel_height) // stride_h + 1

    output_width = (input_width + pad_left + pad_right - kernel_width) // stride_w + 1

    minimum = np.iinfo(values.dtype).min
    output = np.full((channels, output_height, output_width), minimum, dtype=values.dtype,)

    for channel in range(channels):
        for oh in range(output_height):
            for ow in range(output_width):
                maximum = minimum
                for kh in range(kernel_height):
                    for kw in range(kernel_width):
                        ih = oh * stride_h + kh - pad_top
                        iw = ow * stride_w + kw - pad_left
                        if (0 <= ih < input_height and 0 <= iw < input_width):
                            maximum = max( maximum, int(values[channel, ih, iw]),)
                output[channel, oh, ow] = maximum

    return output

def requantize_node_reference(values, node, parameters, config):
    source = node["source"]
    return requantize_reference(values, source["requantization"]["scale"], source["output"]["zero_point"],
                                config["requantize_fractional_bits"],
                                source["input"]["zero_point"] if source["type"] == "Requantize" else 0)

def softmax_reference(values, node, parameters, config):
    source = node["source"]
    attributes = source["attributes"]
    fractional_bits = config["softmax_fractional_bits"]

    if values.ndim == 4 and values.shape[0] == 1:
        values = values[0]

    input_info = source["input"]
    output_info = source["output"]
    input_scale = input_info["scale"]
    output_scale = output_info["scale"]
    output_zero_point = output_info["zero_point"]
    output_bits = output_info["bits"]
    fractional_bits = fractional_bits
    onnx_axis = attributes.get("axis", -1)
    onnx_rank = values.ndim + 1
    normalized_axis = (onnx_axis + onnx_rank if onnx_axis < 0 else onnx_axis)

    if normalized_axis == 0:
        raise ValueError(f"Softmax '{source['name']}' cannot operate over the batch dimension")

    axis = normalized_axis - 1

    if axis < 0 or axis >= values.ndim:
        raise ValueError(f"Softmax '{source['name']}' has invalid axis {onnx_axis} "
                         f"for input shape {values.shape}")

    fixed_one = 1 << fractional_bits
    probability_levels = int(np.rint(1.0 / output_scale))
    output_minimum = -(1 << (output_bits - 1))
    output_maximum = (1 << (output_bits - 1)) - 1
    values = values.astype(np.int64)
    output = np.empty(values.shape, dtype=np.int64)
    moved = np.moveaxis(values, axis, -1)
    moved_output = np.moveaxis(output, axis, -1)

    for index in np.ndindex(moved.shape[:-1]):
        group = moved[index]
        maximum = int(group.max())
        exponentials = np.array([int(np.rint(np.exp(-(maximum - int(value)) * input_scale) * fixed_one))
                                 for value in group], dtype=np.int64)
        normalization_sum = int(exponentials.sum())

        if normalization_sum == 0:
            raise ValueError(f"Softmax '{source['name']}' normalization sum is zero")

        for i, exponential in enumerate(exponentials):
            numerator = int(exponential) * probability_levels
            rounded = int(np.rint(numerator / normalization_sum))
            quantized = rounded + output_zero_point
            moved_output[index + (i,)] = np.clip(quantized, output_minimum, output_maximum)

    return output.astype(
        np.int8 if output_bits == 8 else np.int64
    )

def tanh_node_reference(values, node, parameters, config):
    source = node["source"]
    return tanh_reference(values, source["input"], source["output"])

NODE_HANDLERS = {
    "conv": conv_reference,
    "linear": linear_reference,
    "maxpool": maxpool_reference,
    "relu": relu_reference,
    "flatten": flatten_reference,
    "reshape": reshape_reference,
    "requantize": requantize_node_reference,
    "softmax": softmax_reference,
    "tanh": tanh_node_reference,
}
