#!/usr/bin/env python3
"""Receive-only heartbeat capture. Never writes bytes or clears received data."""
import argparse
import hashlib
import json
import math
import time
from datetime import datetime, timezone
from pathlib import Path

import serial

PATTERN = bytes.fromhex("55 aa 00 ff")


def analyze(data):
    offsets = []
    offset = data.find(PATTERN)
    while offset >= 0:
        offsets.append(offset)
        offset = data.find(PATTERN, offset + len(PATTERN))
    # Opening mid-burst may leave a partial pattern at either edge.
    aligned = bool(offsets) and all(value == PATTERN[(i - offsets[0]) % 4]
                                    for i, value in enumerate(data))
    return {"pattern_hex": PATTERN.hex(" "), "pattern_offsets": offsets,
            "complete_patterns": len(offsets), "consistent_pattern_stream": aligned,
            "repeated_heartbeat": len(offsets) >= 2 and aligned}


def capture(uart, seconds, raw, event, clock=time.monotonic):
    received = bytearray()
    start = clock()
    deadline = start + seconds
    while clock() < deadline:
        uart.timeout = min(0.05, max(0, deadline - clock()))
        chunk = uart.read(max(1, uart.in_waiting))
        if chunk:
            event("rx", offset=len(received), count=len(chunk), hex=chunk.hex(" "))
            received.extend(chunk)
            raw.write(chunk)
            raw.flush()
    return bytes(received), clock() - start


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", default="/dev/cu.usbserial-110")
    parser.add_argument("--baud", type=int, default=115200)
    parser.add_argument("--seconds", type=float, default=6)
    parser.add_argument("--output", type=Path, required=True, help="New directory; never overwritten")
    parser.add_argument("--bitstream", type=Path, help="Record file hash; does not identify the loaded image")
    args = parser.parse_args()
    if not math.isfinite(args.seconds) or args.seconds < 5 or args.baud <= 0:
        parser.error("Listen for at least five seconds with a positive baud rate")
    args.output.mkdir(parents=True, exist_ok=False)
    began = time.monotonic_ns()
    result = {"status": "error", "tx_bytes": 0, "rx_bytes": 0,
              "port": args.port, "baud": args.baud, "requested_seconds": args.seconds,
              "timestamp_scope": "Host read observations, not UART bit arrival times"}
    with (args.output / "events.jsonl").open("x") as events, (args.output / "rx.bin").open("xb") as raw:
        def event(name, **fields):
            record = {"event": name, "utc": datetime.now(timezone.utc).isoformat(),
                      "elapsed_ns": time.monotonic_ns() - began, **fields}
            events.write(json.dumps(record) + "\n")
            events.flush()

        try:
            files = [Path(__file__)] + ([args.bitstream] if args.bitstream else [])
            event("artifacts", sha256={str(p.resolve()): hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
                  bitstream_limit="File hash only; programming identity is recorded separately")
            with serial.Serial(args.port, args.baud, bytesize=serial.EIGHTBITS, parity=serial.PARITY_NONE,
                               stopbits=serial.STOPBITS_ONE, timeout=0.05, xonxoff=False,
                               rtscts=False, dsrdtr=False, exclusive=True) as uart:
                flags = None
                try:
                    import termios
                    local = termios.tcgetattr(uart.fileno())[3]
                    flags = {"ECHO": bool(local & termios.ECHO), "ICANON": bool(local & termios.ICANON)}
                except (ImportError, OSError):
                    pass
                event("serial_open", settings=uart.get_settings(), terminal_flags=flags,
                      dtr=uart.dtr, rts=uart.rts, mode="receive-only; no serial writes")
                data, duration = capture(uart, args.seconds, raw, event)
                result.update(rx_bytes=len(data), actual_listen_seconds=duration,
                              rx_hex=data.hex(" "), **analyze(data))
                result["status"] = "heartbeat_received" if result["repeated_heartbeat"] else "silence" if not data else "unexpected_data"
        except BaseException as error:
            result.update(error=str(error), error_type=type(error).__name__, rx_bytes=raw.tell())
            raise
        finally:
            event("capture_end", **result)
            with (args.output / "summary.json").open("x") as summary:
                json.dump(result, summary, indent=2)
                summary.write("\n")
    print(f"{result['status']}: TX=0, RX={len(data)} bytes, complete patterns={result['complete_patterns']}; {args.output}")


if __name__ == "__main__":
    main()
