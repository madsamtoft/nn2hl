"""Convert an image to a centered 28x28 grayscale PNG."""
import argparse
from pathlib import Path

from PIL import Image, ImageOps


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--invert", action="store_true", help="convert dark ink to a light digit")
    args = parser.parse_args()
    if args.output.suffix.lower() != ".png" or args.input.resolve() == args.output.resolve():
        parser.error("choose a separate .png output file")
    with Image.open(args.input) as source:
        rgba = ImageOps.exif_transpose(source).convert("RGBA")
    gray = Image.new("L", rgba.size, 255 if args.invert else 0)
    gray.paste(rgba.convert("L"), mask=rgba.getchannel("A"))
    if args.invert:
        gray = ImageOps.invert(gray)
    scale = 28 / max(gray.size)
    size = tuple(max(1, round(length * scale)) for length in gray.size)
    resized = gray.resize(size, Image.Resampling.LANCZOS)
    canvas = Image.new("L", (28, 28))
    canvas.paste(resized, ((28 - resized.width) // 2, (28 - resized.height) // 2))
    canvas.save(args.output)


if __name__ == "__main__":
    main()
