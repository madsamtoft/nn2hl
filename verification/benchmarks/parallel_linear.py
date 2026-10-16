"""Reproducible Linear-only FPGA benchmark; run as a module from the repo root.

python3 -m verification.benchmarks.parallel_linear
Then generate integer references with seed 42 and precision 32/24. This creates
new synthetic artifacts only; it never trains or rewrites existing models.
"""
from pathlib import Path

import numpy as np

from ci.generate_models import Graph
from extract.pipeline import extract_model


def main():
    inputs, outputs = 63, 32
    graph = Graph([1, inputs], 1 / 32)
    weights = ((np.arange(outputs * inputs).reshape(outputs, inputs) * 17 + 3) % 15 - 7).astype(np.float32)
    bias = (np.arange(outputs) - 16).astype(np.float32) / 32
    graph.layer("Gemm", "linear", weights, bias, output_scale=4.0, transB=1, relu=True)
    graph.quantize("output_format", 4.0)
    path = Path("artifacts/parallel_linear_int8.onnx")
    graph.save(path, [1, outputs])
    extract_model(path, path.with_suffix(""))


if __name__ == "__main__":
    main()
