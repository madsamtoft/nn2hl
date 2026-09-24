"""Artifact discovery and input-path validation for ONNX extraction."""

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ARTIFACT_DIR = ROOT / "artifacts"

def resolve_exports(model, artifact_dir=None):
    artifact_dir = ARTIFACT_DIR if artifact_dir is None else Path(artifact_dir)
    manifest_path = artifact_dir / f"{model}_exports.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(
            f"Export manifest not found: {manifest_path}. Rerun training to create it, "
            "or use python -m extract with explicit ONNX paths."
        )

    manifest = json.loads(manifest_path.read_text())
    if manifest.get("model") != model or manifest.get("qat") is not True or not manifest.get("exports"):
        raise ValueError(f"Invalid export manifest: {manifest_path}")

    paths = []
    for entry in manifest["exports"]:
        path = (manifest_path.parent / entry["onnx"]).resolve()
        if not path.is_file():
            raise FileNotFoundError(f"Inference artifact not found: {path}. Rerun training to create it.")
        paths.append(path)
    return paths

def validate_paths(paths):
    paths = [Path(path) for path in paths]
    stems = [path.stem for path in paths]
    if len(set(stems)) != len(stems):
        raise ValueError("ONNX input stems must be unique for output directories")
    for path in paths:
        if not path.is_file():
            raise FileNotFoundError(f"ONNX model not found: {path}")
    return paths
