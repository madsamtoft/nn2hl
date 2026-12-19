#!/usr/bin/env python3

import argparse
import hashlib
import json
import math
import time
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import NamedTuple

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import serial
from serial.tools import list_ports

DEFAULT_BAUD = 1_000_000


def parse_args():
    parser = argparse.ArgumentParser(description="Send a quantized INT8 or raw UInt8 tensor to nn2hl over UART")
    parser.add_argument("--port", help="Serial port, e.g. /dev/ttyUSB0 or /dev/cu.usbserial-*")
    parser.add_argument("--baud", type=int, default=DEFAULT_BAUD)
    parser.add_argument("--model", type=Path, help="Generated model JSON used to determine tensor sizes")
    parser.add_argument("--input", type=Path, help="Input tensor file")
    parser.add_argument("--input-mode", choices=("quantized", "raw-uint8"), default="quantized")
    parser.add_argument("--identity", type=Path, help="Generated RTL identity.json for the programmed build")
    parser.add_argument("--input-format", choices=("hex", "decimal", "binary"), default="hex")
    parser.add_argument("--expected", type=Path, help="Optional expected output tensor")
    parser.add_argument("--output", type=Path, metavar="NEW_FILE",
                        help="Save the actual output tensor as HEX (one byte per line, excluding cycles)")
    parser.add_argument("--timeout", type=float, default=10.0)
    recording = parser.add_mutually_exclusive_group()
    recording.add_argument("--diagnostic", type=Path, metavar="NEW_DIR",
                           help="Record raw traffic without interpreting inference results")
    recording.add_argument("--trace", type=Path, metavar="NEW_DIR",
                           help="Record raw traffic while validating an inference response")
    parser.add_argument("--guard-seconds", type=float, default=0.15,
                        help="Listen with the final input byte withheld (default: 0.15 seconds)")
    parser.add_argument("--diagnostic-prefix", type=int, default=16,
                        help="Input bytes sent before the diagnostic pause (default: 16)")
    parser.add_argument("--diagnostic-short-input", action="store_true",
                        help="Allow a short diagnostic probe; reset FPGA before the next request")
    parser.add_argument("--bitstream", type=Path, help="Record this file's hash; does not verify FPGA readback")
    parser.add_argument("--wiring-state", choices=("unknown", "connected", "fpga-tx-disconnected"), default="unknown",
                        help="Operator-reported state for physical isolation evidence (default: unknown)")
    parser.add_argument("--list-ports", action="store_true")
    args = parser.parse_args()
    if (not math.isfinite(args.timeout) or not math.isfinite(args.guard_seconds) or
            args.timeout <= 0 or args.guard_seconds <= 0 or args.baud <= 0 or args.diagnostic_prefix < 0):
        parser.error("Timeout, guard and baud must be positive; diagnostic prefix must be nonnegative")
    if args.diagnostic_short_input and not args.diagnostic:
        parser.error("--diagnostic-short-input requires --diagnostic")
    if args.output and args.diagnostic:
        parser.error("--output requires an inference response and cannot be used with --diagnostic")
    if args.output and (args.output.exists() or args.output.is_symlink()):
        parser.error(f"Output already exists: {args.output}")
    return args


class ProtocolError(RuntimeError):
    pass


class InferenceResponse(NamedTuple):
    output: bytes
    cycles: int


class TransactionTrace:
    """Host observation timestamps, not wire-level or FPGA acceptance timestamps."""
    def __init__(self, directory=None):
        self.directory = directory
        self.started = time.monotonic_ns()
        self.tx = bytearray()
        self.rx = bytearray()
        self.early = bytearray()
        self.stale = bytearray()
        self.events = []
        self.files = {}
        if directory:
            directory.mkdir(parents=True, exist_ok=False)
            for name in ("tx.bin", "rx.bin", "events.jsonl"):
                self.files[name] = (directory / name).open("xb")

    def event(self, event, **fields):
        record = {"event": event, "utc": datetime.now(timezone.utc).isoformat(),
                  "elapsed_ns": time.monotonic_ns() - self.started, **fields}
        self.events.append(record)
        if self.files:
            self.files["events.jsonl"].write((json.dumps(record) + "\n").encode())
            self.files["events.jsonl"].flush()

    def bytes(self, direction, data, phase):
        target = self.tx if direction == "tx" else self.rx
        offset = len(target)
        target.extend(data)
        if direction == "rx" and phase == "incomplete_input":
            self.early.extend(data)
        if direction == "rx" and phase == "before_transaction":
            self.stale.extend(data)
        self.event(direction, phase=phase, offset=offset, count=len(data), hex=data.hex(" "))
        if self.files:
            self.files[f"{direction}.bin"].write(data)
            self.files[f"{direction}.bin"].flush()

    def finish(self, status, **fields):
        self.event("transaction_end", status=status, **fields)
        summary = {"status": status, "tx_bytes": len(self.tx), "rx_bytes": len(self.rx),
                   "early_rx_hex": self.early.hex(" "), "stale_rx_hex": self.stale.hex(" "),
                   "timestamp_scope": "Host read/write observations; not UART bit arrival or FPGA acceptance",
                   **fields}
        if self.directory:
            with (self.directory / "summary.json").open("x") as file:
                json.dump(summary, file, indent=2)
                file.write("\n")
        for file in self.files.values():
            file.close()


def receive(uart, count, phase, trace=None):
    data = uart.read(count)
    if data and trace:
        trace.bytes("rx", data, phase)
    return data


def collect(uart, seconds, phase, trace):
    data = bytearray()
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        data.extend(receive(uart, 4096, phase, trace))
    return bytes(data)


def write_bytes(uart, data, phase, trace):
    if not data:
        return
    trace.event("write_requested", phase=phase, count=len(data), hex=data.hex(" "))
    written = uart.write(data)
    trace.bytes("tx", data[:written], phase)
    if written != len(data):
        raise IOError(f"Only wrote {written}/{len(data)} bytes")
    uart.flush()
    trace.event("host_tx_drained", phase=phase)


def transact(uart, data, output_elements, timeout, guard_seconds, trace,
             diagnostic=False, diagnostic_prefix=16, input_elements=None):
    if not data:
        raise ValueError("Input tensor must be nonempty")
    total = len(data) if input_elements is None else input_elements
    short = len(data) < total
    if len(data) > total or (short and not diagnostic):
        raise ValueError("Incomplete tensors are allowed only as diagnostic probes")
    trace.event("transaction_start", mode="diagnostic" if diagnostic else "inference",
                model_input_elements=total, probe_elements=len(data), complete_tensor=not short)
    # Preserve unsolicited bytes rather than silently flushing evidence.
    stale = receive(uart, uart.in_waiting, "before_transaction", trace)
    if stale and not diagnostic:
        raise ProtocolError("Unsolicited bytes precede the request; reset/re-synchronize the FPGA before retrying")
    prefix = min(diagnostic_prefix, len(data) if short else len(data) - 1) if diagnostic else len(data) - 1
    write_bytes(uart, data[:prefix], "incomplete_input", trace)
    trace.event("incomplete_input_guard_start", sent=prefix, total=total)
    early = collect(uart, guard_seconds, "incomplete_input", trace)
    trace.event("incomplete_input_guard_end", received=len(early))
    if early and not diagnostic:
        raise ProtocolError(f"Received {len(early)} bytes before the complete input tensor was sent; "
                            "response rejected. Reset the FPGA before retrying this interrupted request")
    write_bytes(uart, data[prefix:], "incomplete_input" if short else "complete_input", trace)
    trace.event("short_probe_host_transmission_complete" if short else "request_host_transmission_complete",
                count=len(data), model_input_elements=total, reset_required=short)
    if diagnostic:
        collect(uart, timeout, "incomplete_input" if short else "after_input", trace)
        return None
    deadline = time.monotonic() + timeout
    result = read_exactly(uart, output_elements, timeout, trace, "model_output", deadline)
    cycle_bytes = read_exactly(uart, 8, timeout, trace, "cycle_count", deadline)
    cycles = int.from_bytes(cycle_bytes, "little", signed=False)
    extra = collect(uart, guard_seconds, "after_response", trace)
    if extra:
        raise ProtocolError(f"Received {len(extra)} trailing bytes beyond the {output_elements + 8}-byte response "
                            f"({output_elements} model output + 8 cycle-count bytes)")
    trace.event("response_complete", count=len(result) + 8, output_hex=result.hex(" "),
                cycle_count_hex=cycle_bytes.hex(" "), actual_model_execution_cycles=cycles)
    return InferenceResponse(result, cycles)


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


def validate_input_identity(model_path, mode, identity_path=None):
    """Fail before opening UART when representation/build identities disagree."""
    if identity_path is None:
        if mode == 'raw-uint8':
            raise ValueError('Raw input requires --identity for the programmed build')
        return
    from scripts.input_quantization import input_configuration
    identity = json.loads(identity_path.read_text())
    model_path = Path(model_path)
    if identity['model_sha256'] != hashlib.sha256(model_path.read_bytes()).hexdigest():
        raise ValueError('UART model differs from FPGA build identity')
    config = identity.get('input_configuration', {'mode': 'quantized'})
    if config['mode'] != mode:
        raise ValueError('UART input mode differs from FPGA build identity')
    expected = input_configuration(identity['model'], mode, config.get('contract'), model_path.parent.parent)
    if config != expected:
        raise ValueError('FPGA input configuration is stale or incompatible')


def load_input(path, tensor_format, mode):
    if mode == 'raw-uint8':
        if not path.name.endswith(('.raw-u8.bin', '.raw-u8.hex')):
            raise ValueError('Raw inputs require an explicit .raw-u8.bin or .raw-u8.hex filename')
        if tensor_format != ('binary' if path.name.endswith('.bin') else 'hex'):
            raise ValueError('Raw filename and input format disagree')
    elif '.raw-u8.' in path.name:
        raise ValueError('Raw UInt8 input cannot be sent in quantized mode')
    return load_tensor(path, tensor_format)


def read_exactly(uart, count, timeout, trace=None, phase="response", deadline=None):
    result = bytearray()
    deadline = time.monotonic() + timeout if deadline is None else deadline
    field = "cycle-count" if phase == "cycle_count" else "output"

    while len(result) < count:
        if time.monotonic() >= deadline:
            raise TimeoutError(f"Received {len(result)}/{count} {field} bytes before timeout")
        chunk = receive(uart, count - len(result), phase, trace)
        result.extend(chunk)
        if time.monotonic() > deadline:
            raise TimeoutError(f"Received {len(result)}/{count} {field} bytes after the response deadline")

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
            print(f"{port.device}: {port.description}; {port.hwid}")
        return

    if not args.port or not args.model or not args.input:
        raise SystemExit("--port, --model and --input are required unless --list-ports is used")

    input_elements, output_elements = load_tensor_sizes(args.model)
    validate_input_identity(args.model, args.input_mode, args.identity)
    input_data = load_input(args.input, args.input_format, args.input_mode)

    short_probe = args.diagnostic_short_input and 0 < len(input_data) < input_elements
    if len(input_data) != input_elements and not short_probe:
        raise ValueError(f"Input contains {len(input_data)} elements, model requires {input_elements}")

    expected = load_tensor(args.expected, "hex") if args.expected else None
    if expected is not None and len(expected) != output_elements:
        raise ValueError(f"Expected output contains {len(expected)} elements, model requires {output_elements}")

    print(f"Model: {args.model}")
    print(f"Input mode: {args.input_mode}")
    print(f"Input elements:  {input_elements}")
    print(f"Output elements: {output_elements}")
    print(f"UART: {args.port} @ {args.baud} baud")
    if short_probe:
        print(f"Short raw probe: {len(input_data)}/{input_elements} input bytes; reset FPGA before the next request")

    trace = TransactionTrace(args.diagnostic or args.trace)
    files = [args.model, args.input, Path(__file__)]
    files += [path for path in (args.expected, args.bitstream, args.identity) if path]
    try:
        trace.event("artifacts", sha256={str(p.resolve()): hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
                    bitstream_limit="Supplied file hash; programming/readback verification is separate")
        trace.event("input_representation", input_mode=args.input_mode, identity=str(args.identity) if args.identity else None)
        trace.event("physical_setup", wiring_state=args.wiring_state, source="Operator supplied; not electrically verified")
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
            exclusive=True,
        ) as uart:
            flags = None
            try:
                import termios
                local = termios.tcgetattr(uart.fileno())[3]
                flags = {"ECHO": bool(local & termios.ECHO), "ICANON": bool(local & termios.ICANON)}
            except (ImportError, OSError):
                pass
            trace.event("serial_open", port=args.port, settings=uart.get_settings(),
                        terminal_flags=flags, dtr=uart.dtr, rts=uart.rts)
            response = transact(uart, input_data, output_elements, args.timeout,
                                args.guard_seconds, trace, bool(args.diagnostic), args.diagnostic_prefix,
                                input_elements)
    except BaseException as error:
        trace.finish("error", error=str(error), error_type=type(error).__name__,
                     result_interpreted=False, wiring_state=args.wiring_state)
        raise

    if args.diagnostic:
        trace.finish("diagnostic_capture", protocol_violation=bool(trace.early or trace.stale),
                     result_interpreted=False, wiring_state=args.wiring_state,
                     model_input_elements=input_elements, complete_input=not short_probe, reset_required=short_probe)
        print(f"Raw diagnostic: transmitted {len(trace.tx)} bytes; received {len(trace.rx)} bytes; "
              f"{len(trace.early)} bytes arrived during the incomplete-input guard")
        print(f"Capture: {args.diagnostic}. Received bytes were not interpreted as inference results")
        return

    output_data, cycles = response
    matches = expected is None or output_data == expected
    trace.finish("response_received" if expected is None else "match" if matches else "mismatch",
                 result_interpreted=True, output_hex=output_data.hex(" "),
                 actual_model_execution_cycles=cycles, wiring_state=args.wiring_state)

    print_tensor("FPGA output", output_data)
    print(f"\nFPGA execution:\n  cycles: {cycles}" +
          (" (saturated lower bound)" if cycles == (1 << 64) - 1 else ""))

    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="ascii") as output:
            output.write(output_data.hex("\n").upper() + "\n")
        print(f"Saved FPGA output: {args.output}")

    if expected is not None:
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
    try:
        main()
    except ProtocolError as error:
        raise SystemExit(f"Protocol error: {error}")
