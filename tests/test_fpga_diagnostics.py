import importlib.util
import contextlib
import io
import json
import sys
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"


def module(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / f"{name}.py")
    loaded = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(loaded)
    return loaded


host = module("fpga_uart")


class HostUartTest(unittest.TestCase):
    def test_fragmented_and_empty_reads_preserve_signed_bytes(self):
        class Fragmented:
            chunks = iter([b"\x80", b"", b"\xff\x00", b"\x7f"])

            def read(self, count):
                return next(self.chunks)

        raw = host.read_exactly(Fragmented(), 4, 1)
        self.assertEqual([host.byte_to_int8(b) for b in raw], [-128, -1, 0, 127])

    def test_echo_is_read_as_output_by_unframed_protocol(self):
        class Echo:
            def read(self, count):
                return b"\x52\x1d\x7f\x4c\xdb\x72\x58\xfa\x4e\x7b"[:count]

        self.assertEqual(host.read_exactly(Echo(), 10, 1).hex(), "521d7f4cdb7258fa4e7b")

    def test_int32_hex_is_not_silently_truncated_to_uart_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "tensor.hex"
            path.write_text("FFFFFF80\n")
            with self.assertRaises(ValueError):
                host.load_tensor(path, "hex")


class FakeSerial:
    def __init__(self, complete_input, response=b"", echo=False, stale=b"", fragments=False):
        self.complete_input = complete_input
        self.response = response
        self.echo = echo
        self.pending = bytearray(stale)
        self.written = bytearray()
        self.now = 0.0
        self.fragments = fragments
        self.reads = 0

    @property
    def in_waiting(self):
        return len(self.pending)

    def write(self, data):
        self.written.extend(data)
        if self.echo:
            self.pending.extend(data)
        return len(data)

    def flush(self):
        # A fast valid response can be queued during the final flush. It must
        # not be labelled early by a host-side flush-completion timestamp.
        if self.written == self.complete_input and self.response:
            self.pending.extend(self.response)
            self.response = b""

    def read(self, count):
        self.now += 0.01
        self.reads += 1
        if self.fragments and self.reads % 3 == 0:
            return b""
        size = min(count, 1 if self.fragments else count)
        data = bytes(self.pending[:size])
        del self.pending[:size]
        return data


class TransactionTest(unittest.TestCase):
    data = bytes.fromhex("521d7f4cdb7258fa")

    def run_transaction(self, uart, trace, **options):
        with patch.object(host.time, "monotonic", side_effect=lambda: uart.now):
            return host.transact(uart, self.data, 2, 1, .03, trace, **options)

    def test_echo_rejected_before_final_input_byte_without_result_parsing(self):
        uart = FakeSerial(self.data, echo=True)
        trace = host.TransactionTrace()
        with self.assertRaisesRegex(host.ProtocolError, "before the complete input"):
            self.run_transaction(uart, trace)
        self.assertEqual(uart.written, self.data[:-1])
        self.assertEqual(trace.early, self.data[:-1])
        self.assertFalse(any(e["event"] == "response_complete" for e in trace.events))

    def test_diagnostic_keeps_full_echo_raw_and_records_boundaries(self):
        uart = FakeSerial(self.data, echo=True)
        with tempfile.TemporaryDirectory() as directory:
            dest = Path(directory) / "new-capture"
            trace = host.TransactionTrace(dest)
            result = self.run_transaction(uart, trace, diagnostic=True, diagnostic_prefix=3)
            trace.finish("diagnostic_capture", result_interpreted=False)
            self.assertIsNone(result)
            self.assertEqual((dest / "tx.bin").read_bytes(), self.data)
            self.assertEqual((dest / "rx.bin").read_bytes(), self.data)
            self.assertEqual(trace.early, self.data[:3])
            self.assertEqual(trace.events[0]["event"], "transaction_start")
            self.assertEqual(trace.events[-1]["event"], "transaction_end")
            self.assertTrue(all("utc" in e and "elapsed_ns" in e for e in trace.events))

    def test_short_probe_is_never_marked_as_a_complete_model_request(self):
        uart = FakeSerial(self.data, echo=True)
        trace = host.TransactionTrace()
        self.run_transaction(uart, trace, diagnostic=True, diagnostic_prefix=16, input_elements=784)
        self.assertEqual(uart.written, self.data)
        self.assertEqual(trace.early, self.data)
        self.assertFalse(trace.events[0]["complete_tensor"])
        self.assertFalse(any(e["event"] == "request_host_transmission_complete" for e in trace.events))
        completion = next(e for e in trace.events if e["event"] == "short_probe_host_transmission_complete")
        self.assertTrue(completion["reset_required"])

    def test_short_tensor_is_rejected_by_normal_transaction(self):
        uart = FakeSerial(self.data)
        with self.assertRaisesRegex(ValueError, "diagnostic probes"):
            self.run_transaction(uart, host.TransactionTrace(), input_elements=784)
        self.assertEqual(uart.written, b"")

    def test_fragmented_fast_genuine_response_survives_final_flush(self):
        uart = FakeSerial(self.data, response=b"\x80\xff" + bytes.fromhex("10 32 54 76 98 ba dc fe"), fragments=True)
        trace = host.TransactionTrace()
        self.assertEqual(self.run_transaction(uart, trace), (b"\x80\xff", 0xfedcba9876543210))
        self.assertEqual({e["phase"] for e in trace.events if e["event"] == "rx"},
                         {"model_output", "cycle_count"})
        self.assertEqual(trace.early, b"")

    def test_raw_and_quantized_files_transmit_exact_bytes_with_unchanged_cycle_protocol(self):
        with tempfile.TemporaryDirectory() as directory:
            for mode, name in (('raw-uint8', '5.raw-u8.bin'), ('quantized', '5.quantized-i8.bin')):
                path = Path(directory) / name
                path.write_bytes(bytes(range(256)))
                data = host.load_input(path, 'binary', mode)
                uart = FakeSerial(data, response=b'\x80\xff' + (1234567890123).to_bytes(8, 'little'), fragments=True)
                trace = host.TransactionTrace()
                with patch.object(host.time, 'monotonic', side_effect=lambda: uart.now):
                    response = host.transact(uart, data, 2, 1, .03, trace, input_elements=256)
                self.assertEqual(bytes(uart.written), data)
                self.assertEqual(response.output, b'\x80\xff')
                self.assertEqual(response.cycles, 1234567890123)
                self.assertEqual(len(trace.rx), 10)

    def test_missing_or_truncated_metadata_fails_and_preserves_tensor_and_timer_bytes(self):
        for length in range(8):
            with self.subTest(length=length):
                metadata = bytes(range(length))
                uart = FakeSerial(self.data, response=b"\x80\xff" + metadata, fragments=True)
                trace = host.TransactionTrace()
                with self.assertRaisesRegex(TimeoutError, f"{length}/8 cycle-count bytes"):
                    self.run_transaction(uart, trace)
                self.assertEqual(trace.rx, b"\x80\xff" + metadata)
                self.assertFalse(any(e["event"] == "response_complete" for e in trace.events))

    def test_unsigned_metadata_extremes_and_consecutive_transactions(self):
        uart = FakeSerial(self.data)
        for cycles in (0, 1 << 63, (1 << 64) - 1):
            uart.written.clear()
            uart.response = b"\x80\xff" + cycles.to_bytes(8, "little")
            result = self.run_transaction(uart, host.TransactionTrace())
            self.assertEqual(result.output, b"\x80\xff")
            self.assertEqual(result.cycles, cycles)

    def test_model_metadata_keeps_tensor_size_independent_of_cycle_field(self):
        for elements in (1, 10, 784):
            with self.subTest(elements=elements), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / "model.json"
                path.write_text(json.dumps({"inputs": [{"shape": [1, 8]}], "outputs": [{"shape": [1, elements]}]}))
                inputs, outputs = host.load_tensor_sizes(path)
                self.assertEqual((inputs, outputs), (8, elements))
                tensor = bytes(i % 256 for i in range(elements))
                uart = FakeSerial(self.data, response=tensor + (42).to_bytes(8, "little"))
                trace = host.TransactionTrace()
                with patch.object(host.time, "monotonic", side_effect=lambda: uart.now):
                    response = host.transact(uart, self.data, outputs, 1, .03, trace, input_elements=inputs)
                self.assertEqual(response, (tensor, 42))
                self.assertEqual(sum(e["count"] for e in trace.events
                                     if e["event"] == "rx" and e["phase"] == "model_output"), elements)

    def test_complete_response_preserves_and_labels_unexpected_extra_bytes(self):
        uart = FakeSerial(self.data, response=b"\x80\xff" + (173891).to_bytes(8, "little") + b"extra")
        trace = host.TransactionTrace()
        with self.assertRaisesRegex(host.ProtocolError, "5 trailing bytes beyond the 10-byte response"):
            self.run_transaction(uart, trace)
        extra = b"".join(bytes.fromhex(e["hex"]) for e in trace.events
                         if e["event"] == "rx" and e["phase"] == "after_response")
        self.assertEqual(extra, b"extra")

    def test_metadata_shares_the_tensor_response_deadline(self):
        # Ten fragmented nonempty reads cannot each obtain a new deadline.
        uart = FakeSerial(self.data, response=b"\x80\xff" + bytes(8), fragments=True)
        with patch.object(host.time, "monotonic", side_effect=lambda: uart.now):
            with self.assertRaisesRegex(TimeoutError, "cycle-count"):
                host.transact(uart, self.data, 2, .06, .03, host.TransactionTrace())

    def test_main_reports_cycles_separately_even_for_numerical_mismatch(self):
        class Port(FakeSerial):
            dtr = rts = True

            def __enter__(self):
                return self

            def __exit__(self, *args):
                pass

            def get_settings(self):
                return {}

            def fileno(self):
                raise OSError("Fake serial port")

        for expected, status in (("80 ff", "match"), ("00 ff", "mismatch")):
            with self.subTest(status=status), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "model.json").write_text(json.dumps({"inputs": [{"shape": [1, 8]}], "outputs": [{"shape": [1, 2]}]}))
                (root / "input.hex").write_text(self.data.hex(" "))
                (root / "expected.hex").write_text(expected)
                command = ["fpga_uart.py", "--port", "fake", "--model", str(root / "model.json"),
                           "--input", str(root / "input.hex"), "--expected", str(root / "expected.hex"),
                           "--trace", str(root / "capture"), "--guard-seconds", ".03",
                           "--output", str(root / "capture/output.hex")]
                uart = Port(self.data, response=b"\x80\xff" + (173891).to_bytes(8, "little"))
                output = io.StringIO()
                with patch.object(sys, "argv", command), patch.object(host.serial, "Serial", return_value=uart), \
                        patch.object(host.time, "monotonic", side_effect=lambda: uart.now), contextlib.redirect_stdout(output):
                    if status == "match":
                        host.main()
                    else:
                        with self.assertRaises(SystemExit) as error:
                            host.main()
                        self.assertEqual(error.exception.code, 1)
                self.assertIn("FPGA output (2 elements)", output.getvalue())
                self.assertEqual((root / "capture/output.hex").read_text(), "80\nFF\n")
                self.assertIn("int8: [-128, -1]", output.getvalue())
                self.assertIn("FPGA execution:\n  cycles: 173891", output.getvalue())
                if status == "mismatch":
                    self.assertIn("[0] FPGA=-128, expected=0", output.getvalue())
                summary = json.loads((root / "capture/summary.json").read_text())
                self.assertEqual(summary["status"], status)
                self.assertEqual(summary["actual_model_execution_cycles"], 173891)

    def test_output_rejects_existing_file_and_diagnostic_before_serial_open(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "output.hex"
            for extra in (["--diagnostic", directory], []):
                if not extra:
                    path.write_text("original")
                command = ["fpga_uart.py", "--output", str(path), *extra]
                with patch.object(sys, "argv", command), patch.object(host.serial, "Serial") as serial, \
                        contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                    host.main()
                self.assertEqual(error.exception.code, 2)
                serial.assert_not_called()
            self.assertEqual(path.read_text(), "original")

    def test_stale_bytes_rejected_and_preserved_before_writes(self):
        uart = FakeSerial(self.data, stale=b"old")
        trace = host.TransactionTrace()
        with self.assertRaisesRegex(host.ProtocolError, "Unsolicited"):
            self.run_transaction(uart, trace)
        self.assertEqual(trace.stale, b"old")
        self.assertEqual(uart.written, b"")

    def test_trailing_echo_not_accepted_as_a_short_response(self):
        uart = FakeSerial(self.data, response=b"\x80\xff" + (7).to_bytes(8, "little") + self.data)
        with self.assertRaisesRegex(host.ProtocolError, "trailing"):
            self.run_transaction(uart, host.TransactionTrace())

    def test_recording_never_overwrites_an_existing_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(FileExistsError):
                host.TransactionTrace(Path(directory))

    def test_delayed_nonempty_read_cannot_evade_deadline(self):
        uart = FakeSerial(b"", stale=b"\x80")
        with patch.object(host.time, "monotonic", side_effect=lambda: uart.now):
            with self.assertRaises(TimeoutError):
                host.read_exactly(uart, 1, .005)

    def test_main_diagnostic_never_prints_or_compares_a_tensor(self):
        self.check_main(diagnostic=True)

    def test_main_short_diagnostic_preserves_actual_model_size(self):
        self.check_main(diagnostic=True, model_elements=784, short=True)

    def test_short_input_flag_requires_diagnostic_cli_mode(self):
        with patch.object(sys, "argv", ["fpga_uart.py", "--diagnostic-short-input"]), patch("sys.stderr"):
            with self.assertRaises(SystemExit) as error:
                host.parse_args()
        self.assertEqual(error.exception.code, 2)

    def test_main_early_response_is_logged_and_never_printed_as_output(self):
        self.check_main(diagnostic=False)

    def check_main(self, diagnostic, model_elements=8, short=False):
        class Port(FakeSerial):
            dtr = rts = True

            def __enter__(self):
                return self

            def __exit__(self, *args):
                pass

            def get_settings(self):
                return {"baudrate": 1000000}

            def fileno(self):
                raise OSError("Fake serial port")

        uart = Port(self.data, echo=True)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "model.json").write_text(json.dumps({"inputs": [{"shape": [1, model_elements]}], "outputs": [{"shape": [1, 2]}]}))
            (root / "input.hex").write_text(self.data.hex(" "))
            (root / "expected.hex").write_text("80 ff")
            command = ["fpga_uart.py", "--port", "fake", "--model", str(root / "model.json"),
                       "--input", str(root / "input.hex"), "--expected", str(root / "expected.hex"),
                       "--timeout", "1", "--guard-seconds", ".03", "--diagnostic-prefix", "3",
                       "--diagnostic" if diagnostic else "--trace", str(root / "capture")]
            if short:
                command.append("--diagnostic-short-input")
            if not diagnostic:
                command.extend(["--output", str(root / "output.hex")])
            with patch.object(sys, "argv", command), patch.object(host.serial, "Serial", return_value=uart), \
                    patch.object(host.time, "monotonic", side_effect=lambda: uart.now), \
                    patch.object(host, "print_tensor") as print_tensor, patch("builtins.print"):
                if diagnostic:
                    host.main()
                else:
                    with self.assertRaises(host.ProtocolError):
                        host.main()
                print_tensor.assert_not_called()
            self.assertFalse((root / "output.hex").exists())
            summary = json.loads((root / "capture/summary.json").read_text())
            self.assertEqual(summary["status"], "diagnostic_capture" if diagnostic else "error")
            self.assertTrue(summary["early_rx_hex"])
            if diagnostic:
                self.assertFalse(summary["result_interpreted"])
                self.assertEqual(summary["model_input_elements"], model_elements)
                self.assertEqual(summary["complete_input"], not short)
                self.assertEqual(summary["reset_required"], short)

    def test_partial_write_preserves_the_accepted_byte_count(self):
        uart = FakeSerial(self.data)
        trace = host.TransactionTrace()
        with patch.object(uart, "write", return_value=2):
            with self.assertRaisesRegex(IOError, "2/7"):
                self.run_transaction(uart, trace)
        self.assertEqual(trace.tx, self.data[:2])


if __name__ == "__main__":
    unittest.main()
