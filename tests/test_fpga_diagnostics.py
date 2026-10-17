import importlib.util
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


audit = module("fpga_rom_audit")
host = module("fpga_uart")


def primitive(words, width=9, low=0, high=7, parity=0, extended=False):
    # Construct a synthetic physical INIT image with explicit bit positions.
    image = sum(value << (index * (16 if width == 18 else 8 if width == 9 else width))
                for index, value in words.items())
    attributes = f'''
      (* \\MEM.PORTA.DATA_BIT_LAYOUT = "{'p2_d16' if extended else 'p0_d'+str(high-low+1)}" *)
      (* ram_addr_begin = "0" *) (* ram_addr_end = "1023" *)
      (* ram_offset = "0" *) (* ram_slice_begin = "{low}" *) (* ram_slice_end = "{high}" *)
    '''
    if extended:
        attributes += '(* ram_ext_slice_begin = "18" *) (* ram_ext_slice_end = "31" *)'
    params = [f".INIT_{i:02X}(256'h{(image >> (256*i)) & (2**256-1):064X})" for i in range(64)]
    params += [f".INITP_{i:02X}(256'h{(parity >> (256*i)) & (2**256-1):064X})" for i in range(8)]
    params += [f".READ_WIDTH_A({width})", f".READ_WIDTH_B({18 if extended else 0})"]
    connections = ".ADDRARDADDR({1'b0,1'b0,Q,1'b0,1'b0,1'b0,1'b0}), .ADDRBWRADDR({1'b1,1'b0,Q,1'b0,1'b0,1'b0,1'b0}), .CLKARDCLK(clk)"
    return attributes + "RAMB18E1 #(" + ",".join(params) + ") rom (" + connections + ");"


class RomAuditTest(unittest.TestCase):
    def test_byte_words_include_non_power_of_two_tail(self):
        values, masks, cells = audit.reconstruct(primitive({0: 0x80, 1: 0xff, 2: 0x7f}), 3)
        self.assertEqual(values, [0x80, 0xff, 0x7f])
        self.assertEqual(masks, [255] * 3)
        self.assertEqual(cells, 1)

    def test_bit_planes_cross_init_chunk_boundary(self):
        image = primitive({0: 1, 255: 1, 256: 1}, width=1, low=3, high=3)
        values, _, _ = audit.reconstruct(image, 257)
        self.assertEqual([i for i, value in enumerate(values) if value], [0, 255, 256])
        self.assertEqual(values[256], 8)

    def test_bias_parity_and_upper_half_reconstruct_int32(self):
        value = 0x89abcdef
        body = primitive({0: value & 0xffff, 512: value >> 18}, width=18,
                         high=17, parity=(value >> 16) & 3, extended=True)
        values, masks, _ = audit.reconstruct(body, 1)
        self.assertEqual(values, [value])
        self.assertEqual(masks, [0xffffffff])

    def test_replicas_must_agree(self):
        with self.assertRaisesRegex(ValueError, "disagree"):
            audit.reconstruct(primitive({0: 1}) + primitive({0: 2}), 1)

    def test_incomplete_init_is_rejected(self):
        body = primitive({0: 1}).replace(".INIT_3F(", ".NOT_INIT_3F(")
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            audit.reconstruct(body, 1)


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
        uart = FakeSerial(self.data, response=b"\x80\xff", fragments=True)
        trace = host.TransactionTrace()
        self.assertEqual(self.run_transaction(uart, trace), b"\x80\xff")
        self.assertEqual(trace.early, b"")

    def test_stale_bytes_rejected_and_preserved_before_writes(self):
        uart = FakeSerial(self.data, stale=b"old")
        trace = host.TransactionTrace()
        with self.assertRaisesRegex(host.ProtocolError, "Unsolicited"):
            self.run_transaction(uart, trace)
        self.assertEqual(trace.stale, b"old")
        self.assertEqual(uart.written, b"")

    def test_trailing_echo_not_accepted_as_a_short_response(self):
        uart = FakeSerial(self.data, response=self.data)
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
                return {"baudrate": 115200}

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
            with patch.object(sys, "argv", command), patch.object(host.serial, "Serial", return_value=uart), \
                    patch.object(host.time, "monotonic", side_effect=lambda: uart.now), \
                    patch.object(host, "print_tensor") as print_tensor, patch("builtins.print"):
                if diagnostic:
                    host.main()
                else:
                    with self.assertRaises(host.ProtocolError):
                        host.main()
                print_tensor.assert_not_called()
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
