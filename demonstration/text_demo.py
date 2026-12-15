"""Prepare one tensor per text line and optionally run each through FPGA UART."""

import argparse
import csv
from itertools import count
from pathlib import Path
import subprocess
import sys
import tempfile

import numpy as np
from sklearn.datasets import fetch_california_housing
from sklearn.preprocessing import StandardScaler

from scripts.generate_digits import PRECISION
from training.sms_spam import LABELS, MAX_LENGTH, encode_sms
from verification.reference.graph import generate_node_references
from verification.reference.io import (
    ARTIFACTS, get_quantization, load_model_json, load_parameters, write_hex,
)
from verification.reference.onnx_reference import dequantize, quantize_reference


def sms_samples(lines):
    for line in lines:
        label, tab, message = line.partition("\t")
        if not tab:
            label, message = "", line
        elif label not in LABELS or not message.strip():
            raise ValueError("Expected a message or ham/spam followed by a tab and a message")
        if len(message) > MAX_LENGTH or not message.isascii():
            print(f"SMS encoding uses the first {MAX_LENGTH} characters and replaces non-ASCII with '?'.",
                  file=sys.stderr)
        yield {"message": message, "intended": label}, encode_sms(message).unsqueeze(0).numpy()


def housing_samples(lines, data_dir):
    dataset = fetch_california_housing(data_home=str(data_dir), download_if_missing=False)
    scaler = StandardScaler().fit(dataset.data)
    for line in lines:
        fields = line.replace(",", " ").split()
        index, target = "", ""
        if len(fields) == 1 and fields[0].isdigit():
            index = int(fields[0])
            if index >= len(dataset.data):
                raise ValueError(f"Housing index {index} outside 0..{len(dataset.data) - 1}")
            features = dataset.data[index]
            target = round(float(dataset.target[index]) * 100_000, 2)
        elif len(fields) == dataset.data.shape[1]:
            features = np.asarray(fields, dtype=np.float64)
            if not np.isfinite(features).all():
                raise ValueError("Housing features must be finite")
        else:
            raise ValueError("Expected a zero-based housing row index or eight raw features")
        values = scaler.transform(features.reshape(1, -1)).astype(np.float32)
        if not np.isfinite(values).all():
            raise ValueError("Standardized housing features must be finite")
        yield {"index": index, **dict(zip(dataset.feature_names, features.tolist())), "target_usd": target}, values


def decode(model, data, quant):
    signed = np.frombuffer(data, dtype=np.int8)
    if model == "sms_cnn_int8":
        scores = {label: int(signed[i]) for label, i in LABELS.items()}
        return {"ham_int8": scores["ham"], "spam_int8": scores["spam"],
                "class": max(scores, key=scores.get)}
    values = dequantize(signed, quant["scale"], quant["zero_point"])
    return {"int8": int(signed[0]), "estimate_usd": round(float(values[0]) * 100_000, 2)}


def create_run_directory(model, port, output):
    if output is not None:
        output.mkdir(parents=True, exist_ok=False)
        return output
    root = Path("build/demonstration") / model
    name = "uart" if port else "reference"
    for number in count(1):
        candidate = root / (name if number == 1 else f"{name}-{number:03d}")
        try:
            candidate.mkdir(parents=True)
            return candidate
        except FileExistsError:
            continue


def run(args):
    model = args.model
    meta = load_model_json(model)
    input_q, output_q = get_quantization(meta)
    sms = model == "sms_cnn_int8"
    if (len(meta["inputs"]) != 1 or len(meta["outputs"]) != 1
            or meta["outputs"][0]["shape"] != [1, 2 if sms else 1]
            or input_q["type"] != "int8" or output_q["type"] != "int8"):
        raise ValueError("Unexpected model input/output contract")
    lines = [line for line in args.input.read_text(encoding="utf-8").splitlines() if line.strip()]
    if not lines:
        raise ValueError("Empty input file")
    samples = list(sms_samples(lines) if sms else housing_samples(lines, args.data_dir))
    parameters = load_parameters(meta, model)
    run_dir = create_run_directory(model, args.port, args.output)
    print(f"Run directory: {run_dir}", flush=True)
    matched = True
    with (run_dir / "results.csv").open("x", newline="", encoding="utf-8") as report:
        for i, (details, values) in enumerate(samples, 1):
            if list(values.shape) != meta["inputs"][0]["shape"]:
                raise ValueError(f"Unexpected input shape {values.shape}")
            tensor = quantize_reference(values, input_q)
            with tempfile.TemporaryDirectory() as scratch:
                outputs = generate_node_references(meta, parameters,
                    {meta["inputs"][0]["name"]: tensor}, Path(scratch), 0, PRECISION)
                expected = outputs[meta["outputs"][0]["tensor"]]
            if expected.dtype != np.int8 or expected.size != meta["outputs"][0]["shape"][1]:
                raise ValueError("Unexpected reference output")
            folder = run_dir / f"{i:03d}"
            write_hex(folder / "input.hex", tensor)
            write_hex(folder / "expected.hex", expected)
            row = {"sample": i, **details}
            reference = decode(model, expected.tobytes(), output_q)
            row.update({"reference_" + key: value for key, value in reference.items()})
            if args.port:
                output = folder / "output.hex"
                command = [sys.executable, "-B", "scripts/fpga_uart.py", "--port", args.port,
                           "--model", str(ARTIFACTS / model / "model.json"),
                           "--input", str(folder / "input.hex"), "--output", str(output)]
                if args.baud:
                    command.extend(["--baud", str(args.baud)])
                subprocess.run(command, check=True)
                actual = bytes.fromhex(output.read_text(encoding="ascii"))
                row.update({"fpga_" + key: value for key, value in decode(model, actual, output_q).items()})
                row["exact_match"] = actual == expected.tobytes()
                matched &= row["exact_match"]
            if i == 1:
                writer = csv.DictWriter(report, fieldnames=list(row))
                writer.writeheader()
            writer.writerow(row)
            report.flush()
            print(row, flush=True)
    print(f"Saved {run_dir / 'results.csv'}")
    if not matched:
        raise SystemExit("FPGA output differs from the integer reference. See exact_match in results.csv.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, choices=["sms_cnn_int8", "housing_mlp_int8"])
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, help="New results directory (default: automatically numbered)")
    parser.add_argument("--data-dir", type=Path, default=Path("data"))
    parser.add_argument("--port", help="Omit for software reference only")
    parser.add_argument("--baud", type=int)
    args = parser.parse_args()
    try:
        run(args)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
