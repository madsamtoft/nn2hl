import importlib.util
import tempfile
import unittest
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


if __name__ == "__main__":
    unittest.main()
