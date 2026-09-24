"""Modular ONNX extraction package for hardware generation."""

from .cli import main, parse_args
from .graph import (
    convert_attribute,
    extract_attributes,
    extract_inputs,
    extract_outputs,
    get_consumer_map,
    get_dtype,
    get_identity_map,
    get_initializer_map,
    get_producer_map,
    get_shape,
    resolve_hardware_source,
    resolve_initializer,
    resolve_layer_output,
    resolve_output_tensor,
    resolve_qdq_source,
    resolve_quantized_source,
    resolve_static_tensor,
    scalar_value,
)
from .operators import extract_hardware_nodes, validate_connections
from .parameters import export_bias, export_biases, export_parameters
from .paths import ARTIFACT_DIR, ROOT, resolve_exports, validate_paths
from .pipeline import export_operators, extract_model, extract_paths
from .quantization import (
    extract_quantization,
    make_input_quantization_description,
    make_quantization_description,
)
from .serialization import sanitize_name, write_hex

__all__ = [
    "ARTIFACT_DIR",
    "ROOT",
    "convert_attribute",
    "export_bias",
    "export_biases",
    "export_operators",
    "export_parameters",
    "extract_attributes",
    "extract_hardware_nodes",
    "extract_inputs",
    "extract_model",
    "extract_outputs",
    "extract_paths",
    "extract_quantization",
    "get_consumer_map",
    "get_dtype",
    "get_identity_map",
    "get_initializer_map",
    "get_producer_map",
    "get_shape",
    "main",
    "make_input_quantization_description",
    "make_quantization_description",
    "parse_args",
    "resolve_exports",
    "resolve_hardware_source",
    "resolve_initializer",
    "resolve_layer_output",
    "resolve_output_tensor",
    "resolve_qdq_source",
    "resolve_quantized_source",
    "resolve_static_tensor",
    "sanitize_name",
    "scalar_value",
    "validate_connections",
    "validate_paths",
    "write_hex",
]