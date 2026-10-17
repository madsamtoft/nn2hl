#!/usr/bin/env python3
"""Capture an unframed FPGA UART transaction, including possible input echo.

The optional prefix pause tests for responses before a complete tensor exists.
No received bytes are discarded as echo or silently treated as model outputs.
"""
import argparse
import hashlib
import json
import time
from pathlib import Path

import serial
from fpga_uart import load_tensor, load_tensor_sizes


def collect(uart, seconds):
    data = bytearray()
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        data.extend(uart.read(4096))
    return bytes(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", required=True)
    parser.add_argument("--baud", type=int, default=115200)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--expected", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--bitstream", type=Path, help="Optional identity of the separately programmed bitstream")
    parser.add_argument("--prefix-elements", type=int, default=16)
    parser.add_argument("--capture-seconds", type=float, default=2.0)
    args = parser.parse_args()
    inputs, outputs = load_tensor_sizes(args.model)
    data, expected = load_tensor(args.input, "hex"), load_tensor(args.expected, "hex")
    if len(data) != inputs or len(expected) != outputs:
        parser.error("Tensor lengths disagree with model metadata")
    if not 0 <= args.prefix_elements < inputs or args.capture_seconds <= 0:
        parser.error("Prefix must be shorter than the tensor; capture duration must be positive")
    args.output_dir.mkdir(parents=True, exist_ok=True)
    with serial.Serial(args.port, args.baud, bytesize=serial.EIGHTBITS,
                      parity=serial.PARITY_NONE, stopbits=serial.STOPBITS_ONE,
                      timeout=0.05, write_timeout=3, xonxoff=False,
                      rtscts=False, dsrdtr=False, exclusive=True) as uart:
        stale = uart.read(uart.in_waiting)
        uart.reset_input_buffer()
        before = b""
        if args.prefix_elements:
            prefix = data[:args.prefix_elements]
            if uart.write(prefix) != len(prefix):
                raise IOError("Partial prefix write")
            uart.flush()
            before = collect(uart, 0.15)
        suffix = data[args.prefix_elements:]
        if uart.write(suffix) != len(suffix):
            raise IOError("Partial tensor write")
        uart.flush()
        after = collect(uart, args.capture_seconds)
        settings = uart.get_settings()
        terminal_echo = None
        # Verify that the host terminal driver is in raw mode where supported.
        try:
            import termios
            flags = termios.tcgetattr(uart.fileno())[3]
            terminal_echo = {"ECHO": bool(flags & termios.ECHO), "ICANON": bool(flags & termios.ICANON)}
        except (ImportError, OSError):
            pass
    received = before + after
    (args.output_dir / "received.bin").write_bytes(received)
    (args.output_dir / "received.hex").write_text("".join(f"{b:02X}\n" for b in received))
    files = [args.model, args.input, args.expected, Path(__file__), Path(__file__).with_name("fpga_uart.py")]
    if args.bitstream:
        files.append(args.bitstream)
    report = {
        "port": args.port, "settings": settings, "terminal_flags": terminal_echo,
        "stale_before_transaction_hex": stale.hex(" "),
        "prefix_sent": args.prefix_elements, "before_full_tensor_hex": before.hex(" "),
        "sent_bytes": len(data), "received_bytes": len(received),
        "equals_input": received == data, "equals_expected": received == expected,
        "first_expected_offset": received.find(expected), "raw_hex": received.hex(" "),
        "sha256": {str(p.resolve()): hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
        "bitstream_identity_limit": "Hash of supplied file; programming success must be established separately",
    }
    (args.output_dir / "capture.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({k: v for k, v in report.items() if k != "raw_hex"}, indent=2))


if __name__ == "__main__":
    main()
