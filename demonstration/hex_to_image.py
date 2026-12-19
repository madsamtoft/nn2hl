"""Decode row-major unsigned grayscale HEX into a 28x28 PNG."""

import argparse
from pathlib import Path

from PIL import Image


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True, help="Raw or requantized UInt8 pixel HEX")
    parser.add_argument("--output", type=Path, required=True, help="New grayscale PNG file")
    args = parser.parse_args()

    try:
        pixels = bytes.fromhex(args.input.read_text(encoding="ascii"))
        if len(pixels) != 28 * 28:
            raise ValueError(f"Expected 784 pixel bytes, got {len(pixels)}")
        image = Image.frombytes("L", (28, 28), pixels)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("xb") as output:
            image.save(output, format="PNG")
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
