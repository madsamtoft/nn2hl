from pathlib import Path

import onnx
from onnx import helper, numpy_helper

import argparse

ROOT = Path(__file__).resolve().parent.parent
ARTIFACT_DIR = ROOT / "artifacts"

MAX_VALUES_TO_PRINT = 10

def parse_args():
    parser = argparse.ArgumentParser(
        description="Inspect an ONNX model"
    )

    parser.add_argument(
        "model",
        help="Model name without .onnx extension",
    )

    return parser.parse_args()

def format_shape(value_info):
    tensor_type = value_info.type.tensor_type

    if not tensor_type.HasField("shape"):
        return "unknown"

    dimensions = []

    for dim in tensor_type.shape.dim:
        if dim.HasField("dim_value"):
            dimensions.append(str(dim.dim_value))
        elif dim.HasField("dim_param"):
            dimensions.append(dim.dim_param)
        else:
            dimensions.append("?")

    return "[" + ", ".join(dimensions) + "]"

def print_model_info(model):
    print("=" * 80)
    print("MODEL INFORMATION")
    print("=" * 80)

    print(f"IR version: {model.ir_version}")
    print(f"Producer: {model.producer_name}")
    print(f"Producer version: {model.producer_version}")
    print(f"Graph name: {model.graph.name}")

    print("\nOpsets:")

    for opset in model.opset_import:
        domain = opset.domain if opset.domain else "ai.onnx"
        print(f"  {domain}: {opset.version}")

def print_inputs(model):
    print("\n" + "=" * 80)
    print("MODEL INPUTS")
    print("=" * 80)

    initializer_names = {
        initializer.name
        for initializer in model.graph.initializer
    }

    for input_info in model.graph.input:
        # Some older ONNX models may list initializers as inputs.
        if input_info.name in initializer_names:
            continue

        dtype = helper.tensor_dtype_to_string(
            input_info.type.tensor_type.elem_type
        )

        print(f"Name:  {input_info.name}")
        print(f"Shape: {format_shape(input_info)}")
        print(f"Type:  {dtype}")
        print()

def print_outputs(model):
    print("=" * 80)
    print("MODEL OUTPUTS")
    print("=" * 80)

    for output_info in model.graph.output:
        dtype = helper.tensor_dtype_to_string(
            output_info.type.tensor_type.elem_type
        )

        print(f"Name:  {output_info.name}")
        print(f"Shape: {format_shape(output_info)}")
        print(f"Type:  {dtype}")
        print()

def print_node_summary(model):
    print("\n" + "=" * 80)
    print("NODE SUMMARY")
    print("=" * 80)

    counts = {}

    for node in model.graph.node:
        counts[node.op_type] = counts.get(node.op_type, 0) + 1

    for op_type, count in sorted(counts.items()):
        print(f"{op_type}: {count}")

def print_nodes(model):
    print("=" * 80)
    print("GRAPH NODES")
    print("=" * 80)

    for index, node in enumerate(model.graph.node):
        print(f"\nNode {index}")
        print(f"  Name:      {node.name or '<unnamed>'}")
        print(f"  Operation: {node.op_type}")

        print("  Inputs:")

        for input_name in node.input:
            print(f"    - {input_name}")

        print("  Outputs:")

        for output_name in node.output:
            print(f"    - {output_name}")

        if node.attribute:
            print("  Attributes:")

            for attribute in node.attribute:
                value = helper.get_attribute_value(attribute)
                print(f"    {attribute.name}: {value}")

def print_initializers(model):
    print("\n" + "=" * 80)
    print("INITIALIZERS / TRAINED PARAMETERS")
    print("=" * 80)

    for initializer in model.graph.initializer:
        array = numpy_helper.to_array(initializer)

        dtype = helper.tensor_dtype_to_string(
            initializer.data_type
        )

        print(f"\nName:  {initializer.name}")
        print(f"Shape: {list(array.shape)}")
        print(f"Type:  {dtype}")
        print(f"Count: {array.size}")

        flattened = array.flatten()

        number_to_print = min(
            MAX_VALUES_TO_PRINT,
            flattened.size,
        )

        print(
            f"Values (first {number_to_print}): "
            f"{flattened[:number_to_print]}"
        )

        if flattened.size > MAX_VALUES_TO_PRINT:
            print(
                f"  ... {flattened.size - MAX_VALUES_TO_PRINT} "
                "more values"
            )

def main():
    args = parse_args()

    model_path = ARTIFACT_DIR / f"{args.model}.onnx"

    if not model_path.exists():
        raise FileNotFoundError(
            f"ONNX model not found: {model_path}"
        )

    print(f"Loading model: {model_path}")

    model = onnx.load(model_path)

    # Check that the ONNX graph is structurally valid.
    onnx.checker.check_model(model)

    print("ONNX model is valid.\n")

    print_model_info(model)
    print_inputs(model)
    print_outputs(model)
    print_node_summary(model)
    print_nodes(model)
    print_initializers(model)


if __name__ == "__main__":
    main()