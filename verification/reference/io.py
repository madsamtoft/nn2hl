import json
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent.parent
ARTIFACTS = ROOT / "artifacts"

def load_model_json(model_name):
    path = ARTIFACTS / model_name / "model.json"
    if not path.exists(): raise FileNotFoundError(f"Model JSON not found: {path}")
    with path.open() as file: return json.load(file)

def write_hex(path, values):
    path.parent.mkdir(parents=True, exist_ok=True)
    flat = values.reshape(-1)
    bits = values.dtype.itemsize * 8
    mask = (1 << bits) - 1
    digits = bits // 4
    with path.open("w") as file:
        for value in flat:
            unsigned = int(value) & mask
            file.write(f"{unsigned:0{digits}X}\n")

def read_hex(path, bits, signed):
    values = []
    modulus = 1 << bits
    with path.open() as file:
        for line in file:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            raw = int(line.removeprefix("0x").removeprefix("0X"), 16,)
            if signed and raw >= (1 << (bits - 1)):
                raw -= modulus
            values.append(raw)

    return np.array(values)

def load_parameters(model_json, model_name):
    parameters = {}
    directory = ARTIFACTS / model_name
    for name, parameter in model_json["parameters"].items():
        values = read_hex(directory / parameter["file"], parameter["bits"], parameter["signed"])
        parameters[name] = values.reshape(parameter["shape"])

    return parameters

def get_models():
    return sorted(path.parent.name for path in ARTIFACTS.glob("*/model.json")
                  if (ARTIFACTS/ f"{path.parent.name}.onnx").exists())

def get_quantization(model_json):
    input_info = model_json["inputs"][0]
    output_info = model_json["outputs"][0]

    input_name = input_info["name"]
    output_tensor = output_info.get("tensor")

    if output_tensor is None:
        raise ValueError("Model output does not specify a tensor")

    quantization = model_json["quantization"]

    if input_name not in quantization:
        raise ValueError(f"No quantization information for input '{input_name}'")

    if output_tensor not in quantization:
        raise ValueError(f"No quantization information for output '{output_tensor}'")

    return (quantization[input_name], quantization[output_tensor])