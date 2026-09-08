import argparse
from pathlib import Path

import numpy as np
import onnxruntime as ort

from onnxruntime.quantization import (
    CalibrationDataReader,
    CalibrationMethod,
    QuantFormat,
    QuantType,
    quantize_static,
)

from torch.utils.data import DataLoader

from .datasets import get_dataset


ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
ARTIFACT_DIR = ROOT / "artifacts"


class CalibrationReader(CalibrationDataReader):
    def __init__(
            self,
            model_path,
            dataset,
            num_samples=100,
    ):
        session = ort.InferenceSession(
            str(model_path),
            providers=["CPUExecutionProvider"],
        )

        self.input_name = session.get_inputs()[0].name
        self.num_samples = num_samples

        self.loader = DataLoader(
            dataset,
            batch_size=1,
            shuffle=False,
        )

        self.rewind()

    def get_next(self):
        if self.count >= self.num_samples:
            return None

        try:
            inputs, _ = next(self.iterator)
        except StopIteration:
            return None

        self.count += 1

        return {
            self.input_name: inputs.numpy().astype(np.float32)
        }

    def rewind(self):
        self.iterator = iter(self.loader)
        self.count = 0


def parse_args():
    parser = argparse.ArgumentParser()

    parser.add_argument("--model", required=True)
    parser.add_argument("--dataset", required=True)

    parser.add_argument(
        "--calibration-samples",
        type=int,
        default=100,
    )

    return parser.parse_args()


def main():
    args = parse_args()

    input_path = ARTIFACT_DIR / f"{args.model}.onnx"
    output_path = ARTIFACT_DIR / f"{args.model}_int8.onnx"

    if not input_path.exists():
        raise FileNotFoundError(
            f"ONNX model not found: {input_path}"
        )

    dataset, _ = get_dataset(
        args.dataset,
        DATA_DIR,
    )

    reader = CalibrationReader(
        input_path,
        dataset,
        num_samples=args.calibration_samples,
    )

    print(f"Model:   {args.model}")
    print(f"Dataset: {args.dataset}")
    print(f"Input:   {input_path}")
    print(f"Output:  {output_path}")

    quantize_static(
        model_input=input_path,
        model_output=output_path,
        calibration_data_reader=reader,
        quant_format=QuantFormat.QDQ,
        activation_type=QuantType.QInt8,
        weight_type=QuantType.QInt8,
        calibrate_method=CalibrationMethod.MinMax,
        op_types_to_quantize=[
            "Conv",
            "Gemm",
            "MatMul",
        ],
        per_channel=False,
        extra_options={
            "ActivationSymmetric": True,
            "WeightSymmetric": True,
        },
    )

    print(f"Saved quantized ONNX: {output_path}")


if __name__ == "__main__":
    main()