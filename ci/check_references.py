"""Fail on stale/incomplete vectors or any unreviewed ONNX numerical difference."""
import hashlib
import json
from pathlib import Path

from verification.reference.graph import expand_nodes, node_directory


KNOWN_SOFTMAX = {
    "integer": [[0, 0, 53, 10, 60, 4, 0, 1, 0, 1], [0, 74, 5, 0, 23, 20, 4, 0, 0, 0]],
    "onnx": [[0, 0, 52, 10, 59, 4, 0, 1, 0, 1], [0, 73, 5, 0, 23, 20, 4, 0, 0, 0]],
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_output(name, source, index, output, other):
    if name == "ci_softmax_int8":
        expected = "".join(f"{x & 255:02X}\n" for x in KNOWN_SOFTMAX[source][index]).encode()
        if output != expected:
            raise RuntimeError(f"Unreviewed Softmax output change: {source}, vector {index}")
    elif name == "ci_chain_int8":
        if output != other:
            raise RuntimeError("Unexpected ONNX difference in the exact chain fixture")
    else:
        raise RuntimeError(f"Unclassified CI model: {name}")


def check_model(name, source):
    artifacts = Path("artifacts")
    directory = Path("verification/vectors") / ("onnx" if source == "onnx" else "") / name
    metadata = artifacts / name / "model.json"
    model = json.loads(metadata.read_text())
    manifest = json.loads((directory / "reference.json").read_text())
    expected = {"model": name, "reference_source": source, "node_reference_source": "integer",
                "tests": 2, "seed": 42, "precision": {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24},
                "onnxruntime_graph_optimization": "ORT_DISABLE_ALL",
                "model_sha256": sha(metadata), "onnx_sha256": sha(artifacts / (name + ".onnx"))}
    for key, value in expected.items():
        if manifest.get(key) != value:
            raise RuntimeError(f"Stale or incompatible reference {name}/{source}: {key}")
    parameters = {p["file"]: sha(artifacts / name / p["file"]) for p in model["parameters"].values()}
    if manifest["parameter_sha256"] != parameters:
        raise RuntimeError("Parameter hash mismatch")
    nodes = expand_nodes(model)
    if not nodes:
        raise RuntimeError("No expanded model nodes")
    for index in range(2):
        for root in [directory, *[node_directory(directory, n["name"]) for n in nodes]]:
            for kind in ("input", "output"):
                path = root / f"{kind}_{index:03d}.hex"
                if not path.is_file() or not path.read_text().strip():
                    raise RuntimeError(f"Missing or empty vector: {path}")
        other = Path("verification/vectors") / ("" if source == "onnx" else "onnx") / name
        if (directory / f"input_{index:03d}.hex").read_bytes() != (other / f"input_{index:03d}.hex").read_bytes():
            raise RuntimeError("Reference sources used different inputs")
        output = (directory / f"output_{index:03d}.hex").read_bytes()
        check_output(name, source, index, output, (other / f"output_{index:03d}.hex").read_bytes())
    return len(nodes)


if __name__ == "__main__":
    for model in ("ci_chain_int8", "ci_softmax_int8"):
        for source in ("integer", "onnx"):
            print(model, source, "verified nodes:", check_model(model, source))
    print("Known Softmax differences (all other elements exact):")
    print(json.dumps(KNOWN_SOFTMAX, indent=2))
