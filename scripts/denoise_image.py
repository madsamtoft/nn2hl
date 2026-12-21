"""Denoise a 28x28 grayscale image with the exported CNN on the CPU."""
import argparse
from pathlib import Path
import sys

import numpy as np

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from scripts.denoising_demo import display_image, read_digit
from verification.reference.onnx_reference import create_model_session


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--model", type=Path, default=Path("artifacts/denoising_cnn_int8.onnx"))
    args = parser.parse_args()
    if args.output.suffix.lower() != ".png" or args.input.resolve() == args.output.resolve():
        parser.error("choose a separate .png output file")
    pixels = np.asarray(read_digit(args.input), dtype=np.float32) / 255
    session = create_model_session(args.model)
    result, = session.run(None, {session.get_inputs()[0].name: pixels[None, None]})
    display_image(result[0, 0]).save(args.output)


if __name__ == "__main__":
    main()
