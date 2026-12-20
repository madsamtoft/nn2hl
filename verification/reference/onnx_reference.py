import math

import numpy as np
import onnx
import onnxruntime as ort

from .io import write_hex

def create_model_session(source_path):
    # Preserve original operator semantics: QDQ fusion can substitute approximate
    # kernels (e.g. QLinearSoftmax floors the reciprocal output scale).
    options = ort.SessionOptions()
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    return ort.InferenceSession(str(source_path), sess_options=options, providers=["CPUExecutionProvider"])

def get_integer_range(data_type):
    if data_type == "int8": return -128, 127, np.int8
    if data_type == "uint8": return 0, 255, np.uint8
    raise ValueError(f"Unsupported quantized type: {data_type}")

def dequantize(values, scale, zero_point):
    return (values.astype(np.float32) - zero_point) * scale

def create_debug_model(source_path, output_path, tensor_names):
    model = onnx.load(source_path)
    model = onnx.shape_inference.infer_shapes(model)

    value_infos = {}
    for value in list(model.graph.input): value_infos[value.name] = value
    for value in list(model.graph.output): value_infos[value.name] = value
    for value in list(model.graph.value_info): value_infos[value.name] = value

    existing_outputs = {output.name for output in model.graph.output}

    for tensor_name in tensor_names:
        if tensor_name in existing_outputs: continue
        if tensor_name not in value_infos: raise ValueError(f"Could not determine ONNX type/shape for ", f"intermediate tensor '{tensor_name}'")
        output = model.graph.output.add()
        output.CopyFrom(value_infos[tensor_name])
        existing_outputs.add(tensor_name)

    onnx.save(model, output_path)

def create_quantize_session(scale, zero_point, data_type, shape):
    type_map = {"int8": (onnx.TensorProto.INT8, np.int8), "uint8": (onnx.TensorProto.UINT8, np.uint8)}
    if data_type not in type_map: raise ValueError(f"Unsupported quantized type: {data_type}")

    output_type, zero_point_dtype = type_map[data_type]
    input_info = onnx.helper.make_tensor_value_info("input", onnx.TensorProto.FLOAT, list(shape))
    output_info = onnx.helper.make_tensor_value_info("output", output_type, list(shape))

    scale_tensor = onnx.numpy_helper.from_array(np.array(scale, dtype=np.float32), name="scale")
    zero_point_tensor = onnx.numpy_helper.from_array(np.array(zero_point, dtype=zero_point_dtype), name="zero_point")

    quantize_node = onnx.helper.make_node("QuantizeLinear", inputs=["input", "scale", "zero_point"], outputs=["output"])

    graph = onnx.helper.make_graph(
        [quantize_node],
        "quantize_reference",
        [input_info],
        [output_info],
        initializer=[scale_tensor, zero_point_tensor],
    )

    model = onnx.helper.make_model(
        graph,
        opset_imports=[onnx.helper.make_operatorsetid("", 13)],
        ir_version=13,
    )

    onnx.checker.check_model(model)

    return ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"],)

def quantize_reference(values, quantization):
    _, _, dtype = get_integer_range(quantization["type"])
    if np.issubdtype(values.dtype, np.integer):
        return values.astype(dtype)

    session = create_quantize_session(
        quantization["scale"],
        quantization["zero_point"],
        quantization["type"],
        values.shape,
    )

    return session.run(["output"], {"input": values.astype(np.float32)})[0]

def create_requantize_session(scale, zero_point, vector_size):
    input_info = onnx.helper.make_tensor_value_info(
        "input",
        onnx.TensorProto.INT32,
        [vector_size],
    )

    output_info = onnx.helper.make_tensor_value_info(
        "output",
        onnx.TensorProto.INT8,
        [vector_size],
    )

    scale_tensor = onnx.numpy_helper.from_array(
        np.array(1.0 / scale, dtype=np.float32),
        name="scale",
    )

    zero_point_tensor = onnx.numpy_helper.from_array(
        np.array(zero_point, dtype=np.int8),
        name="zero_point",
    )

    cast_node = onnx.helper.make_node(
        "Cast",
        inputs=["input"],
        outputs=["input_float"],
        to=onnx.TensorProto.FLOAT,
    )

    quantize_node = onnx.helper.make_node(
        "QuantizeLinear",
        inputs=["input_float", "scale", "zero_point"],
        outputs=["output"],
    )

    graph = onnx.helper.make_graph(
        [cast_node, quantize_node],
        "requantize_reference",
        [input_info],
        [output_info],
        initializer=[scale_tensor, zero_point_tensor],
    )

    model = onnx.helper.make_model(
        graph,
        opset_imports=[onnx.helper.make_operatorsetid("", 13)],
        ir_version=13,
    )

    onnx.checker.check_model(model)

    return ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])


def divide_round_even_signed(numerator, denominator):
    negative = numerator < 0
    numerator = abs(int(numerator))

    quotient, remainder = divmod(numerator, denominator)
    twice_remainder = remainder * 2

    if twice_remainder > denominator:
        quotient += 1
    elif twice_remainder == denominator and quotient % 2 != 0:
        quotient += 1

    return -quotient if negative else quotient


def requantize_reference(values, scale, zero_point, fractional_bits, input_zero_point=0):
    # Reproduces the hardware fixed-point calculation
    fixed_one = 1 << fractional_bits

    # Match Math.round on the positive Double scale. Adding 0.5 directly
    # can round the value immediately below 0.5 up to 1.0.
    fraction, whole = math.modf(float(scale) * fixed_one)
    fixed_scale = int(min(whole, (1 << 63) - 1)) + (fraction >= 0.5)
    if fixed_scale <= 0:
        raise ValueError(f"Scale {scale} is too small to represent")
    output_minimum = -128
    output_maximum = 127
    values = values.astype(np.int64)
    output = np.empty(values.shape, dtype=np.int8)

    for index in np.ndindex(values.shape):
        product = (int(values[index]) - input_zero_point) * fixed_scale
        rounded = divide_round_even_signed(product, fixed_one)
        shifted = rounded + zero_point
        output[index] = np.clip(shifted, output_minimum, output_maximum)

    return output

def tanh_reference(values, input_quantization, output_quantization):
    float_input = dequantize(
        values,
        input_quantization["scale"],
        input_quantization["zero_point"],
    )

    float_output = np.tanh(float_input)
    return quantize_reference(float_output, output_quantization)

def generate_requantize_inputs(scale, zero_point):
    values = {-1, 0, 1}
    for output_value in range(-128, 128):
        quantized_value = output_value - zero_point
        boundary = (quantized_value + 0.5) / scale
        center = int(np.floor(boundary))
        for offset in range(-2, 3):
            value = center + offset
            if np.iinfo(np.int32).min <= value <= np.iinfo(np.int32).max:
                values.add(value)

    return np.array(sorted(values), dtype=np.int32)
