"""Prepare the clean and noisy digit panels and optionally run the FPGA denoiser."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

import numpy as np
from PIL import Image, ImageDraw

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))


def display_image(values):
    return Image.fromarray(np.rint(values.clip(0, 1) * 255).astype(np.uint8))


def read_digit(path):
    with Image.open(path) as image:
        if image.mode != "L" or image.size != (28, 28):
            raise ValueError("expected a 28x28 grayscale image")
        return image.copy()


def uart_image(values, model, input_file, trace_dir, port, identity):
    from verification.reference.io import get_quantization
    from verification.reference.onnx_reference import dequantize, quantize_reference

    metadata = json.loads(model.read_text())
    if ([t["shape"] for t in metadata["inputs"]] != [list(values.shape)] or
            [t["shape"] for t in metadata["outputs"]] != [[1, 1, 28, 28]]):
        raise ValueError("model dimensions differ from the requested demo")
    iq, oq = get_quantization(metadata)
    if iq["type"] != "int8" or oq["type"] != "int8":
        raise ValueError("expected signed INT8 input and output")
    input_file.write_bytes(quantize_reference(values, iq).tobytes())
    command = [sys.executable, "-m", "scripts.fpga_uart", "--model", model, "--port", port,
               "--input", input_file, "--input-format", "binary", "--trace", trace_dir]
    if identity:
        command.extend(["--identity", identity])
    subprocess.run(command, check=True)
    summary = json.loads((trace_dir / "summary.json").read_text())
    raw = bytes.fromhex(summary["output_hex"])
    return dequantize(np.frombuffer(raw, np.int8), oq["scale"], oq["zero_point"]).reshape(28, 28)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    parser.add_argument("output_dir", type=Path, help="new directory for this run")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--port", help="UART port of board programmed with the denoiser")
    parser.add_argument("--identity", type=Path)
    parser.add_argument("--model", type=Path, default=Path("artifacts/denoising_cnn_int8/model.json"))
    args = parser.parse_args()
    if args.port and not args.model.is_file():
        parser.error(f"missing denoiser metadata: {args.model}")
    if args.identity and not args.port:
        parser.error("--identity requires --port")
    clean = read_digit(args.image)
    rng = np.random.default_rng(args.seed)
    noise = rng.standard_normal((28, 28), dtype=np.float32) * 0.25
    noisy = np.clip(np.asarray(clean, dtype=np.float32) / 255 + noise, 0, 1)
    noisy_image = display_image(noisy)
    dest = args.output_dir
    dest.mkdir(parents=True, exist_ok=False)
    clean.save(dest / "clean.png")
    noisy_image.save(dest / "noisy.png")
    if args.port:
        output = display_image(uart_image(noisy[None, None], args.model, dest / "noisy.quantized-i8.bin",
                                          dest / "uart", args.port, args.identity))
        output.save(dest / "fpga.png")
        figure = Image.new("L", (528, 194), 255)
        draw = ImageDraw.Draw(figure)
        panels = [(clean, "(a) Clean reference"), (noisy_image, "(b) Noisy input"),
                  (output, "(c) FPGA reconstruction")]
        for i, (image, label) in enumerate(panels):
            figure.paste(image.resize((168, 168), Image.Resampling.NEAREST), (180 * i, 0))
            draw.text((180 * i + 84, 180), label, fill=0, anchor="mm")
        figure.save(dest / "comparison.png")


if __name__ == "__main__":
    main()
