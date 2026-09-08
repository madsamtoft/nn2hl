"""Select inference artifacts from training metadata, then extract their ONNX graphs."""
import argparse
import json
from pathlib import Path

from .extraction.extract import extract_paths

ARTIFACT_DIR = Path(__file__).resolve().parent.parent / "artifacts"


def resolve_exports(model, artifact_dir=ARTIFACT_DIR):
    manifest_path = artifact_dir / f"{model}_exports.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(
            f"Export manifest not found: {manifest_path}. Rerun training to create it, "
            "or use python -m training.extraction.extract with explicit ONNX paths."
        )
    manifest = json.loads(manifest_path.read_text())
    if manifest.get("model") != model or not isinstance(manifest.get("qat"), bool) or not manifest.get("exports"):
        raise ValueError(f"Invalid export manifest: {manifest_path}")
    paths = []
    for entry in manifest["exports"]:
        path = (manifest_path.parent / entry["onnx"]).resolve()
        if not manifest["qat"]:
            path = path.with_name(path.stem + "_int8.onnx")
        if not path.is_file():
            raise FileNotFoundError(
                f"Quantized inference artifact not found: {path}. "
                "Train with QAT or run supported post-training quantization before extraction."
            )
        paths.append(path)
    return paths


def main():
    parser = argparse.ArgumentParser(description="Extract the quantized inference artifacts of a training run")
    parser.add_argument("--model", required=True)
    parser.add_argument("--skip-test-resources", action="store_true")
    args = parser.parse_args()
    extract_paths(resolve_exports(args.model), skip_test_resources=args.skip_test_resources)


if __name__ == "__main__":
    main()
