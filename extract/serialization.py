"""Small serialization helpers shared by parameter exporters."""

import re

def sanitize_name(name):
    """Convert an ONNX tensor name into a safe filename."""
    return re.sub(r"[^a-zA-Z0-9_-]", "_", name)

def write_hex(array, path, bits):
    """Write signed integers as one two's-complement hexadecimal value per line."""
    if bits % 4 != 0:
        raise ValueError("Bit width must be divisible by 4 for hex output")

    hex_digits = bits // 4
    mask = (1 << bits) - 1
    with path.open("w") as file:
        for value in array.flatten():
            file.write(f"{int(value) & mask:0{hex_digits}X}\n")