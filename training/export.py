import json
import os
from pathlib import Path

import torch
from torch.ao.quantization import disable_observer

def export_onnx(model, example_input, path, qat=False):
    model = model.cpu()
    model.eval()

    example_input = example_input.cpu()

    if qat:
        # Freeze the quantization parameters determined during QAT.
        # Fake quantization itself remains enabled.
        model.apply(disable_observer)

    torch.onnx.export(
        model,
        (example_input,),
        path,
        input_names=["input"],
        output_names=["output"],
        opset_version=17,

        # torch.export/dynamo currently has problems tracing
        # torch.ao FakeQuantize modules.
        dynamo=not qat,

        external_data=False,
    )

def save_artifacts(model, example_input, output_dir, name, qat=False):
    if qat:
        weights_path = output_dir / f"{name}_qat.pt"
        onnx_path = output_dir / f"{name}_int8.onnx"
    else:
        weights_path = output_dir / f"{name}.pt"
        onnx_path = output_dir / f"{name}.onnx"

    torch.save(
        model.state_dict(),
        weights_path,
    )

    export_onnx(
        model,
        example_input,
        onnx_path,
        qat=qat,
    )

    print(f"Saved weights: {weights_path}")
    print(f"Saved ONNX:    {onnx_path}")



def write_manifest(model_name, networks, output_dir, artifact_dir, qat=False):
    artifact_dir.mkdir(parents=True, exist_ok=True)
    path = artifact_dir / f"{model_name}_exports.json"
    exports = [
        {"name": network.name,
         "onnx": os.path.relpath((output_dir / (network.name + ("_int8" if qat else "") + ".onnx")).resolve(), path.parent.resolve())}
        for network in networks.values() if network.export
    ]
    manifest = {"model": model_name, "qat": qat, "exports": exports}
    temporary = path.with_suffix(".json.tmp")
    temporary.write_text(json.dumps(manifest, indent=2) + "\n")
    temporary.replace(path)
    print(f"Saved export manifest: {path}")
    return path
