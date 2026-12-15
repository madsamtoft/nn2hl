"""Write a 28x28 MNIST image as row-major grayscale HEX without inversion."""

import argparse
from pathlib import Path

from PIL import Image


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True, help="28x28 image")
    parser.add_argument("--output", type=Path, required=True, help="New .raw-u8.hex file")
    args = parser.parse_args()

    try:
        with Image.open(args.input) as image:
            if image.size != (28, 28):
                raise ValueError(f"Expected a 28x28 image, got {image.width}x{image.height}")
            pixels = image.convert("L").tobytes()
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="ascii") as output:
            output.write(pixels.hex("\n").upper() + "\n")
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
