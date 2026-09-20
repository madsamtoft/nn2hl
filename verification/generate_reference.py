import argparse
import json
import tempfile
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort

ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / "artifacts"
VERIFICATION = ROOT / "verification"

def parse_args():
    parser = argparse.ArgumentParser()

    parser.add_argument(
        "--model",
        required=True,
        help="Model name, e.g. simple_mnist_int8",
    )

    parser.add_argument(
        "--tests",
        type=int,
        default=10,
        help="Number of reference vectors to generate",
    )

    parser.add_argument(
        "--seed",
        type=int,
        default=None,
        help="Random seed",
    )

    return parser.parse_args()

def load_model_json(model_name):
    path = ARTIFACTS / model_name / "model.json"

    if not path.exists():
        raise FileNotFoundError(f"Model JSON not found: {path}")

    with path.open() as file:
        return json.load(file)

def get_quantization(model_json):
    input_info = model_json["inputs"][0]
    output_info = model_json["outputs"][0]

    input_name = input_info["name"]
    output_tensor = output_info.get("tensor")

    if output_tensor is None:
        raise ValueError("Model output does not specify a tensor")

    quantization = model_json["quantization"]

    if input_name not in quantization:
        raise ValueError(f"No quantization information for input '{input_name}'")

    if output_tensor not in quantization:
        raise ValueError(f"No quantization information for output '{output_tensor}'")

    return quantization[input_name], quantization[output_tensor]

def get_integer_range(data_type):
    if data_type == "int8":
        return -128, 127, np.int8

    if data_type == "uint8":
        return 0, 255, np.uint8

    raise ValueError(f"Unsupported quantized type: {data_type}")

def dequantize(values, scale, zero_point):
    return (values.astype(np.float32) - zero_point) * scale

def write_hex(path, values):
    flat = values.reshape(-1)

    bits = values.dtype.itemsize * 8
    mask = (1 << bits) - 1
    digits = bits // 4

    with path.open("w") as file:
        for value in flat:
            unsigned = int(value) & mask
            file.write(f"{unsigned:0{digits}X}\n")

def get_node_tensor(node, field):
    value = node.get(field)

    if isinstance(value, str):
        return value

    if isinstance(value, dict):
        return value.get("tensor")

    return None

def get_operator_references(model_json):
    quantization = model_json["quantization"]

    operators = []

    for node in model_json["nodes"]:
        input_tensor = get_node_tensor(node, "input")
        output_tensor = get_node_tensor(node, "output")

        if input_tensor is None or output_tensor is None:
            print(
                f"Warning: could not determine input/output tensors "
                f"for node {node['index']}, skipping"
            )
            continue

        if input_tensor not in quantization:
            print(
                f"Warning: no quantization information for "
                f"node {node['index']} input '{input_tensor}', skipping"
            )
            continue

        if output_tensor not in quantization:
            print(
                f"Warning: no quantization information for "
                f"node {node['index']} output '{output_tensor}', skipping"
            )
            continue

        operators.append(
            {
                "index": node["index"],
                "type": node["type"],
                "input_tensor": input_tensor,
                "output_tensor": output_tensor,
            }
        )

    return operators

def create_debug_model(source_path,output_path,tensor_names,):
    model = onnx.load(source_path)
    model = onnx.shape_inference.infer_shapes(model)
    value_infos = {}

    for value in list(model.graph.input):
        value_infos[value.name] = value

    for value in list(model.graph.output):
        value_infos[value.name] = value

    for value in list(model.graph.value_info):
        value_infos[value.name] = value

    existing_outputs = {output.name for output in model.graph.output}

    for tensor_name in tensor_names:
        if tensor_name in existing_outputs:
            continue

        if tensor_name not in value_infos:
            raise ValueError(
                f"Could not determine ONNX type/shape for "
                f"intermediate tensor '{tensor_name}'")

        output = model.graph.output.add()
        output.CopyFrom(value_infos[tensor_name])

        existing_outputs.add(tensor_name)

    onnx.save(model, output_path)

def quantize_reference(values, quantization):
    _, _, dtype = get_integer_range(quantization["type"])

    if np.issubdtype(values.dtype, np.integer):
        return values.astype(dtype)

    session = create_quantize_session(
        scale=quantization["scale"],
        zero_point=quantization["zero_point"],
        data_type=quantization["type"],
        shape=values.shape,
    )

    return session.run(["output"], { "input": values.astype(np.float32)})[0]

def create_quantize_session(scale, zero_point, data_type, shape):
    type_map = {
        "int8": (onnx.TensorProto.INT8, np.int8),
        "uint8": (onnx.TensorProto.UINT8, np.uint8)
    }

    if data_type not in type_map:
        raise ValueError(f"Unsupported quantized type: {data_type}")

    output_type, zero_point_dtype = type_map[data_type]

    input_info = onnx.helper.make_tensor_value_info("input", onnx.TensorProto.FLOAT, list(shape))
    output_info = onnx.helper.make_tensor_value_info("output", output_type, list(shape))

    scale_tensor = onnx.numpy_helper.from_array(np.array(scale, dtype=np.float32),name="scale",)

    zero_point_tensor = onnx.numpy_helper.from_array(
        np.array(zero_point, dtype=zero_point_dtype),
        name="zero_point",
    )

    quantize_node = onnx.helper.make_node(
        "QuantizeLinear",
        inputs=["input", "scale", "zero_point"],
        outputs=["output"]
    )

    graph = onnx.helper.make_graph(
        [quantize_node],
        "quantize_reference",
        [input_info],
        [output_info],
        initializer=[scale_tensor, zero_point_tensor]
    )

    model = onnx.helper.make_model(
        graph,
        opset_imports=[onnx.helper.make_operatorsetid("", 13)],
        ir_version=13
    )

    onnx.checker.check_model(model)

    return ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])

def create_requantize_session(scale, zero_point, vector_size):
    input_info = onnx.helper.make_tensor_value_info("input", onnx.TensorProto.INT32, [vector_size])
    output_info = onnx.helper.make_tensor_value_info("output", onnx.TensorProto.INT8, [vector_size])

    scale_tensor = onnx.numpy_helper.from_array(np.array(1.0 / scale, dtype=np.float32), name="scale")

    zero_point_tensor = onnx.numpy_helper.from_array(np.array(zero_point, dtype=np.int8), name="zero_point")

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
        initializer=[scale_tensor, zero_point_tensor]
    )

    model = onnx.helper.make_model(
        graph,
        opset_imports=[onnx.helper.make_operatorsetid("", 13)],
        ir_version=13
    )

    onnx.checker.check_model(model)

    return ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])

def generate_requantize_inputs(scale, zero_point):
    values = {-1, 0, 1}

    # Generate accumulator values around every int8 rounding boundary.
    for output_value in range(-128, 128):
        quantized_value = output_value - zero_point
        boundary = (quantized_value + 0.5) / scale
        center = int(np.floor(boundary))

        for offset in range(-2, 3):
            value = center + offset

            if np.iinfo(np.int32).min <= value <= np.iinfo(np.int32).max:
                values.add(value)

    return np.array(sorted(values),dtype=np.int32,)

def generate_requantize_references(model_json, output_directory):
    for node in model_json["nodes"]:
        if "requantization" not in node:
            continue

        scale = node["requantization"]["scale"]
        zero_point = node["output"]["zero_point"]

        values = generate_requantize_inputs(scale, zero_point)

        session = create_requantize_session(scale, zero_point,len(values),)

        outputs = session.run(
            ["output"],
            {
                "input": values,
            },
        )[0]

        directory = (
                output_directory
                / f"{node['index']:03d}_{node['type'].lower()}_requantize"
        )

        directory.mkdir(
            parents=True,
            exist_ok=True,
        )

        write_hex(
            directory / "input_000.hex",
            values,
            )

        write_hex(
            directory / "output_000.hex",
            outputs,
            )

        print(
            f"Requantize [{node['index']:03d}] "
            f"{node['type']}: "
            f"{len(values)} vectors"
        )

def main():
    args = parse_args()

    model_name = args.model

    # ========================================================================
    # Paths
    # ========================================================================

    onnx_path = ARTIFACTS / f"{model_name}.onnx"

    if not onnx_path.exists():
        raise FileNotFoundError(f"ONNX model not found: {onnx_path}")

    output_directory = (VERIFICATION / "vectors" / model_name)

    output_directory.mkdir(parents=True, exist_ok=True,)

    # ========================================================================
    # Load model metadata
    # ========================================================================

    model_json = load_model_json(model_name)

    input_shape = (model_json["inputs"][0]["shape"])

    if input_shape[0] != 1:
        raise ValueError("Reference generator currently supports batch size 1")

    input_quant, output_quant = (get_quantization(model_json))

    input_min, input_max, input_dtype = (get_integer_range(input_quant["type"]))

    operators = get_operator_references(model_json)

    input_name = model_json["inputs"][0]["name"]
    output_tensor = model_json["outputs"][0]["tensor"]

    # Collect ONNX intermediate tensors
    reference_names = []
    for operator in operators:
        for tensor_name in (operator["input_tensor"], operator["output_tensor"],):
            if (tensor_name != input_name and tensor_name not in reference_names):
                reference_names.append(tensor_name)

    # Create operator directories
    for operator in operators:
        operator_directory = (output_directory / f"{operator['index']:03d}_{operator['type'].lower()}")
        operator_directory.mkdir(parents=True, exist_ok=True,)

    # Generate Requantization Reference
    generate_requantize_references(model_json,output_directory)

    # Random generator
    rng = np.random.default_rng(args.seed)

    # ========================================================================
    # Temporary debug ONNX model
    # ========================================================================

    with tempfile.TemporaryDirectory() as temp_directory:
        debug_onnx_path = (Path(temp_directory) / f"{model_name}_debug.onnx")
        create_debug_model(onnx_path, debug_onnx_path, reference_names)

        # ONNX Runtime
        session = ort.InferenceSession(str(debug_onnx_path), providers=["CPUExecutionProvider"])

        onnx_input = session.get_inputs()[0]

        print(f"Model:       {model_name}")
        print(f"ONNX:        {onnx_path}")
        print(f"Input:       {onnx_input.name}")
        print(f"Input shape: {input_shape}")
        print(f"Tests:       {args.tests}")
        print(f"Vectors:     {output_directory}")

        print("Operators:")

        for operator in operators:
            print(
                f"  [{operator['index']:03d}] "
                f"{operator['type']}: "
                f"{operator['input_tensor']} -> "
                f"{operator['output_tensor']}"
            )

        # ====================================================================
        # Generate reference vectors
        # ====================================================================

        for test_index in range(args.tests):
            # Generate quantized input
            quantized_input = rng.integers(
                input_min,
                input_max + 1,
                size=input_shape,
                dtype=np.int16,
                ).astype(input_dtype)

            # Convert to ONNX floating-point input
            float_input = dequantize(
                quantized_input,
                scale=input_quant["scale"],
                zero_point=input_quant["zero_point"],
            )

            # Run ONNX
            reference_outputs = session.run(reference_names, {onnx_input.name: float_input})

            # Build tensor lookup
            quantized_tensors = {
                input_name: quantized_input
            }

            for tensor_name, values in zip(reference_names, reference_outputs):
                tensor_quantization = (model_json["quantization"][tensor_name])

                quantized_tensors[tensor_name] = (quantize_reference(values, tensor_quantization))

            # Write model input/output
            model_input_path = (output_directory / f"input_{test_index:03d}.hex")
            model_output_path = (output_directory / f"output_{test_index:03d}.hex")

            write_hex(model_input_path, quantized_input)
            write_hex(model_output_path, quantized_tensors[output_tensor],)

            # Write operator input/output vectors
            for operator in operators:

                operator_directory = (output_directory / f"{operator['index']:03d}_{operator['type'].lower()}")

                operator_input = quantized_tensors[operator["input_tensor"]]
                operator_output = quantized_tensors[operator["output_tensor"]]

                operator_input_path = (operator_directory / f"input_{test_index:03d}.hex")
                operator_output_path = (operator_directory / f"output_{test_index:03d}.hex")

                write_hex(operator_input_path, operator_input)
                write_hex(operator_output_path, operator_output)

            print(f"[{test_index:03d}] "
                  f"{model_input_path.name} -> "
                  f"{model_output_path.name}")

if __name__ == "__main__":
    main()