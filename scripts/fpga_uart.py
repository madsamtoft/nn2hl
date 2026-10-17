#!/usr/bin/env python3

import argparse
import json
import time
from pathlib import Path

import serial
from serial.tools import list_ports


def parse_args():
    parser = argparse.ArgumentParser(description="Send an int8 tensor to nn2hl over UART")
    parser.add_argument("--port", help="Serial port, e.g. /dev/ttyUSB0 or /dev/cu.usbserial-*")
    parser.add_argument("--baud", type=int, default=115200)
    parser.add_argument("--model", type=Path, help="Generated model JSON used to determine tensor sizes")
    parser.add_argument("--input", type=Path, help="Input tensor file")
    parser.add_argument("--input-format", choices=("hex", "decimal", "binary"), default="hex")
    parser.add_argument("--expected", type=Path, help="Optional expected output tensor")
    parser.add_argument("--timeout", type=float, default=10.0)
    parser.add_argument("--list-ports", action="store_true")
    return parser.parse_args()


def tensor_elements(shape):
    result = 1
    for dimension in shape:
        result *= dimension
    return result


def load_tensor_sizes(path):
    with path.open() as file:
        model = json.load(file)

    input_elements = tensor_elements(model["inputs"][0]["shape"])
    output_elements = tensor_elements(model["outputs"][0]["shape"])

    return input_elements, output_elements


def int8_to_byte(value):
    if value < -128 or value > 127:
        raise ValueError(f"Value {value} does not fit in int8")
    return value & 0xFF


def byte_to_int8(value):
    return value if value < 128 else value - 256


def load_tensor(path, tensor_format):
    if tensor_format == "binary":
        return path.read_bytes()

    tokens = path.read_text().split()

    if tensor_format == "hex":
        values = [int(token.removeprefix("0x"), 16) for token in tokens]
        if any(value < 0 or value > 255 for value in values):
            raise ValueError("HEX tensor values must be between 00 and FF")
        return bytes(values)

    values = [int(token) for token in tokens]
    return bytes(int8_to_byte(value) for value in values)


def read_exactly(uart, count, timeout):
    result = bytearray()
    deadline = time.monotonic() + timeout

    while len(result) < count:
        chunk = uart.read(count - len(result))

        if chunk:
            result.extend(chunk)
            continue

        if time.monotonic() >= deadline:
            raise TimeoutError(f"Received {len(result)}/{count} output bytes before timeout")

    return bytes(result)


def print_tensor(name, data):
    signed = [byte_to_int8(value) for value in data]
    hexadecimal = " ".join(f"{value:02x}" for value in data)

    print(f"{name} ({len(data)} elements)")
    print(f"  int8: {signed}")
    print(f"  hex:  {hexadecimal}")


def main():
    args = parse_args()

    if args.list_ports:
        for port in list_ports.comports():
            print(f"{port.device}: {port.description}")
        return

    if not args.port or not args.model or not args.input:
        raise SystemExit("--port, --model and --input are required unless --list-ports is used")

    input_elements, output_elements = load_tensor_sizes(args.model)
    input_data = load_tensor(args.input, args.input_format)

    if len(input_data) != input_elements:
        raise ValueError(f"Input contains {len(input_data)} elements, model requires {input_elements}")

    print(f"Model: {args.model}")
    print(f"Input elements:  {input_elements}")
    print(f"Output elements: {output_elements}")
    print(f"UART: {args.port} @ {args.baud} baud")

    with serial.Serial(
            port=args.port,
            baudrate=args.baud,
            bytesize=serial.EIGHTBITS,
            parity=serial.PARITY_NONE,
            stopbits=serial.STOPBITS_ONE,
            timeout=0.05,
            write_timeout=args.timeout,
            xonxoff=False,
            rtscts=False,
            dsrdtr=False,
    ) as uart:
        uart.reset_input_buffer()

        print(f"Sending {len(input_data)} bytes...")
        written = uart.write(input_data)

        if written != len(input_data):
            raise IOError(f"Only wrote {written}/{len(input_data)} bytes")

        uart.flush()

        print(f"Waiting for {output_elements} bytes...")
        output_data = read_exactly(uart, output_elements, args.timeout)

    print_tensor("FPGA output", output_data)

    if args.expected:
        expected = load_tensor(args.expected, "hex")

        if len(expected) != output_elements:
            raise ValueError(f"Expected output contains {len(expected)} elements, model requires {output_elements}")

        if output_data != expected:
            print_tensor("Expected output", expected)

            mismatches = [
                (index, byte_to_int8(actual), byte_to_int8(reference))
                for index, (actual, reference) in enumerate(zip(output_data, expected))
                if actual != reference
            ]

            print(f"FAILED: {len(mismatches)} mismatching elements")

            for index, actual, reference in mismatches:
                print(f"  [{index}] FPGA={actual}, expected={reference}")

            raise SystemExit(1)

        print("PASS: FPGA output matches expected output")


if __name__ == "__main__":
    main()