"""Fail on stale/incomplete vectors or any unreviewed ONNX numerical difference."""
import json
from pathlib import Path

from verification.reference.provenance import validate_references, sha256


KNOWN_SOFTMAX = {
    "integer": [[0, 0, 53, 10, 60, 4, 0, 1, 0, 1], [0, 74, 5, 0, 23, 20, 4, 0, 0, 0]],
    "onnx": [[0, 0, 52, 10, 59, 4, 0, 1, 0, 1], [0, 73, 5, 0, 23, 20, 4, 0, 0, 0]],
}


def check_output(name, source, index, output, other):
    artifact = Path('verification/vectors') / ('onnx' if source == 'onnx' else '') / name / f'output_{index:03d}.hex'
    if name == "ci_softmax_int8":
        expected = "".join(f"{x & 255:02X}\n" for x in KNOWN_SOFTMAX[source][index]).encode()
        if output != expected:
            raise RuntimeError(f"Unreviewed Softmax output change: model={name} source={source} index={index} "
                               f"artifact={artifact} expected={expected!r} observed={output!r}")
    elif name == "ci_chain_int8":
        if output != other:
            raise RuntimeError(f"Unexpected ONNX difference: model={name} source={source} index={index} "
                               f"artifact={artifact} expected=counterpart {other!r} observed={output!r}")
    else:
        raise RuntimeError(f"Unclassified CI model: {name}")


def check_model(name, source):
    result = validate_references(name, source, 2,
        {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24})
    # Numerical cross-source checks must not compare against an unvalidated counterpart.
    validate_references(name, "integer" if source == "onnx" else "onnx", 2,
        {"requantize_fractional_bits": 32, "softmax_fractional_bits": 24})
    directory = Path("verification/vectors") / ("onnx" if source == "onnx" else "") / name
    manifest = json.loads((directory / "reference.json").read_text())
    if manifest.get("seed") != 42 or manifest.get("tests") != 2:
        raise RuntimeError(f"CI reference contract model={name} source={source} index=all "
                           f"artifact={directory / 'reference.json'} expected seed=42/tests=2, "
                           f"observed seed={manifest.get('seed')}/tests={manifest.get('tests')}")
    for index in range(2):
        other = Path("verification/vectors") / ("" if source == "onnx" else "onnx") / name
        current_input = directory / f"input_{index:03d}.hex"
        other_input = other / f"input_{index:03d}.hex"
        if current_input.read_bytes() != other_input.read_bytes():
            raise RuntimeError(f"Reference sources used different inputs: model={name} source={source} index={index} "
                               f"artifact={current_input} expected={sha256(other_input)} observed={sha256(current_input)}")
        output = (directory / f"output_{index:03d}.hex").read_bytes()
        check_output(name, source, index, output, (other / f"output_{index:03d}.hex").read_bytes())
    return result["expanded_nodes"]


if __name__ == "__main__":
    for model in ("ci_chain_int8", "ci_softmax_int8"):
        for source in ("integer", "onnx"):
            print(model, source, "verified nodes:", check_model(model, source))
    print("Known Softmax differences (all other elements exact):")
    print(json.dumps(KNOWN_SOFTMAX, indent=2))
