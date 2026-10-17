import importlib.util
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("fpga_uart_listen", ROOT / "scripts/fpga_uart_listen.py")
listen = importlib.util.module_from_spec(spec)
spec.loader.exec_module(listen)


class ListenTest(unittest.TestCase):
    def test_partial_edges_are_allowed_but_noise_and_silence_are_not_heartbeats(self):
        self.assertTrue(listen.analyze(b"\xaa\x00\xff" + listen.PATTERN * 3 + b"\x55")["repeated_heartbeat"])
        self.assertFalse(listen.analyze(b"")["repeated_heartbeat"])
        self.assertFalse(listen.analyze(listen.PATTERN)["repeated_heartbeat"])
        self.assertFalse(listen.analyze(listen.PATTERN * 2 + b"noise")["repeated_heartbeat"])

    def test_fragmented_capture_records_bytes_without_any_transmit_api(self):
        class ReceiveOnly:
            now = 0
            chunks = [b"\x55", b"\xaa\x00", b"\xff\x55\xaa\x00\xff"]
            in_waiting = 0

            def read(self, count):
                self.now += 1
                return self.chunks.pop(0) if self.chunks else b""

        uart = ReceiveOnly()  # No write/flush/reset-buffer methods exist.
        raw = io.BytesIO()
        events = []
        data, duration = listen.capture(uart, 5, raw, lambda name, **fields: events.append(fields),
                                        clock=lambda: uart.now)
        self.assertEqual(data, listen.PATTERN * 2)
        self.assertEqual(raw.getvalue(), data)
        self.assertGreaterEqual(duration, 5)
        self.assertEqual([e["offset"] for e in events], [0, 1, 3])
        self.assertTrue(listen.analyze(data)["repeated_heartbeat"])

    def test_cli_preserves_existing_output_and_rejects_short_capture(self):
        with tempfile.TemporaryDirectory() as directory:
            marker = Path(directory) / "rx.bin"
            marker.write_bytes(b"preserve")
            with patch("sys.argv", ["listen", "--output", directory]), patch.object(listen.serial, "Serial") as serial:
                with self.assertRaises(FileExistsError):
                    listen.main()
                serial.assert_not_called()
            self.assertEqual(marker.read_bytes(), b"preserve")
            with patch("sys.argv", ["listen", "--output", directory, "--seconds", "4"]):
                with self.assertRaises(SystemExit) as error:
                    listen.main()
                self.assertEqual(error.exception.code, 2)
