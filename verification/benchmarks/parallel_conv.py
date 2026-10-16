"""Reproducible Conv-heavy Q/DQ benchmark, without training existing models.

Run from the repository root with python3 -m verification.benchmarks.parallel_conv.
Generate references with seed 42 and fractional precision 32/24 afterward.
"""
from pathlib import Path

import numpy as np

from ci.generate_models import Graph
from extract.pipeline import extract_model


def main():
    graph = Graph([1, 3, 9, 11], 1 / 32)
    weights = ((np.arange(8 * 3 * 3 * 3).reshape(8, 3, 3, 3) * 17 + 3) % 15 - 7).astype(np.float32)
    bias = (np.arange(8) - 4).astype(np.float32) / 32
    graph.layer("Conv", "conv", weights, bias, output_scale=4.0, relu=True,
                kernel_shape=[3, 3], pads=[1, 1, 1, 1])
    graph.quantize("output_format", 4.0)
    path = Path("artifacts/parallel_conv_int8.onnx")
    graph.save(path, [1, 8, 9, 11])
    extract_model(path, path.with_suffix(""))


if __name__ == "__main__":
    main()
