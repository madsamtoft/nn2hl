"""Generate MNIST GAN samples or a latent-space interpolation, on CPU or FPGA."""
import argparse
from pathlib import Path
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from scripts.denoising_demo import uart_image
from verification.reference.onnx_reference import create_model_session


def latent(seed):
    return np.random.default_rng(seed).standard_normal((1, 100), dtype=np.float32)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--seeds", nargs="+", type=int, default=list(range(6)))
    mode.add_argument("--interpolate", nargs=2, type=int, metavar=("START", "END"),
                      help="render five evenly spaced linear blends between two seeded vectors")
    parser.add_argument("--output-dir", type=Path)
    parser.add_argument("--artifacts", type=Path, default=Path("artifacts"))
    parser.add_argument("--port", help="UART port of board programmed with the quantized generator")
    parser.add_argument("--identity", type=Path)
    args = parser.parse_args()
    seeds = args.interpolate or args.seeds
    if min(seeds) < 0 or len(set(seeds)) != len(seeds):
        parser.error("seeds must be distinct nonnegative integers")
    if args.identity and not args.port:
        parser.error("--identity requires --port")
    backend = "fpga" if args.port else "cpu"
    directory = args.output_dir or Path("figures/PixelFigures") / f"gan_{backend}"
    model = args.artifacts / "gan_generator_int8" / "model.json"
    if args.port:
        if not model.is_file():
            parser.error(f"missing generator metadata: {model}")
        if directory.exists():
            parser.error("choose a new --output-dir for the FPGA capture")
    else:
        session = create_model_session(args.artifacts / "gan_generator_int8.onnx")
    directory.mkdir(parents=True, exist_ok=not args.port)
    if args.interpolate:
        start, end = map(latent, seeds)
        weights = np.linspace(0, 1, 5, dtype=np.float32)
        name = f"interpolation_{seeds[0]}_to_{seeds[1]}"
        samples = [(f"{name}_{i}", f"t = {t:g}", (1-t)*start + t*end) for i, t in enumerate(weights)]
        columns, tile, gap, label_height = 5, 224, 16, 48
        try:
            font = ImageFont.truetype("DejaVuSans.ttf", 25)
        except OSError:
            font = ImageFont.load_default(size=25)
    else:
        name = "grid"
        samples = [(f"seed_{s}", f"Seed {s}", latent(s)) for s in seeds]
        columns, tile, gap, label_height = min(3, len(seeds)), 168, 12, 24
        font = None
    rows = (len(samples) + columns - 1) // columns
    grid = Image.new("L", (columns * (tile + gap) - gap, rows * (tile + label_height)), 255)
    draw = ImageDraw.Draw(grid)
    for i, (stem, label, vector) in enumerate(samples):
        if args.port:
            trace = directory / ("uart_" + stem.removeprefix("seed_"))
            values = uart_image(vector, model, directory / f"{stem}.quantized-i8.bin",
                                trace, args.port, args.identity)
        else:
            output, = session.run(None, {session.get_inputs()[0].name: vector})
            values = output.reshape(28, 28)
        image = Image.fromarray(np.rint((np.clip(values, -1, 1) + 1) * 127.5).astype(np.uint8))
        image.save(directory / f"{stem}.png")
        x, y = (i % columns) * (tile + gap), (i // columns) * (tile + label_height)
        grid.paste(image.resize((tile, tile), Image.Resampling.NEAREST), (x, y))
        draw.text((x + tile // 2, y + tile + label_height // 2), label, fill=0, anchor="mm", font=font)
    grid.save(directory / f"{name}.png")
    print(directory / f"{name}.png")


if __name__ == "__main__":
    main()
