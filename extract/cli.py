"""Command-line interface for the extractor package."""

import argparse
from pathlib import Path

from .paths import resolve_exports
from .pipeline import extract_paths


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description="Export an ONNX model for Chisel")
    parser.add_argument("--model", help="Training model name from an export manifest")
    parser.add_argument("paths", type=Path, nargs="*", help="Paths to quantized ONNX files")
    args = parser.parse_args(argv)
    if bool(args.model) == bool(args.paths):
        parser.error("Provide either --model NAME or one or more ONNX paths")
    return args


def main(argv=None):
    args = parse_args(argv)
    paths = resolve_exports(args.model) if args.model else args.paths
    extract_paths(paths)
