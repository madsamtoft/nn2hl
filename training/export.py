import json
import os

import torch
from torch.ao.quantization import disable_observer


def artifact_paths(output_dir, name):
    return output_dir / f"{name}_qat.pt", output_dir / f"{name}_int8.onnx"


def export_onnx(model, example_input, path):
    model = model.cpu()
    model.eval()

    example_input = example_input.cpu()

    # Freeze the quantization parameters determined during QAT.
    # Fake quantization itself remains enabled in the exported QDQ graph.
    model.apply(disable_observer)

    torch.onnx.export(
        model,
        (example_input,),
        path,
        input_names=["input"],
        output_names=["output"],
        opset_version=17,

        # torch.export/dynamo currently has problems tracing FakeQuantize modules.
        dynamo=False,

        external_data=False,
    )

def save_artifacts(model, example_input, output_dir, name):
    weights_path, onnx_path = artifact_paths(output_dir, name)

    torch.save(
        model.state_dict(),
        weights_path,
    )

    export_onnx(model, example_input, onnx_path)

    print(f"Saved weights: {weights_path}")
    print(f"Saved ONNX:    {onnx_path}")

def write_manifest(model_name, networks, output_dir, artifact_dir):
    artifact_dir.mkdir(parents=True, exist_ok=True)
    path = artifact_dir / f"{model_name}_exports.json"
    exports = [
        {
            "name": network.name,
            "onnx": os.path.relpath(artifact_paths(output_dir, network.name)[1].resolve(), path.parent.resolve()),
        }
        for network in networks.values() if network.export
    ]
    manifest = {"model": model_name, "qat": True, "exports": exports}
    temporary = path.with_suffix(".json.tmp")
    temporary.write_text(json.dumps(manifest, indent=2) + "\n")
    temporary.replace(path)
    print(f"Saved export manifest: {path}")
    return path
