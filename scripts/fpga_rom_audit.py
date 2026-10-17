#!/usr/bin/env python3
"""Compare Vivado RAMB INIT bits with parameter HEX data, without simulation.

The mapping JSON is a list of {module, file, bits, signed}. Inspect the routed
hierarchy to establish that mapping; module numbering is build-specific.
Supports non-parity single-port RAMB slices and the observed RAMB18 18+14-bit
dual-port bias packing. Other packing fails explicitly. Reconstructed files
contain semantic-width words. This audits INIT contents, not runtime addressing.
"""
import argparse
import hashlib
import json
import re
from pathlib import Path


def reconstruct(body, count):
    values, masks = [0] * count, [0] * count
    cells = 0
    for match in re.finditer(r"RAMB(18|36)E1\s*#\((.*?)\)\s*([A-Za-z_]\w*)\s*\(", body, re.S):
        config = match.group(2)
        prefix = body[:match.start()]
        # Attributes immediately preceding this primitive describe its logical slice.
        attributes = dict(re.findall(r'(ram_\w+) = "(\d+)"', prefix[-700:]))
        extended = "ram_ext_slice_begin" in attributes
        layout = re.findall(r'DATA_BIT_LAYOUT\s*=\s*"([^"]+)"', prefix[-900:])
        if not layout or (not extended and not re.fullmatch(r"p0_d\d+", layout[-1])):
            raise ValueError("Only explicit non-parity layouts are supported")
        get = lambda key: int(attributes[key])
        first, last = get("ram_addr_begin"), get("ram_addr_end")
        low, high = get("ram_slice_begin"), get("ram_slice_end")
        if get("ram_offset") != 0:
            raise ValueError("Nonzero physical RAM offset")
        width = int(re.search(r"\.READ_WIDTH_A\((\d+)\)", config).group(1))
        other = int(re.search(r"\.READ_WIDTH_B\((\d+)\)", config).group(1))
        if (other != 0 and not extended) or width not in (1, 2, 4, 9, 18, 36):
            raise ValueError("Unsupported read-port configuration")
        stride = {1: 1, 2: 2, 4: 4, 9: 8, 18: 16, 36: 32}[width]
        if high - low + 1 > stride and not extended:
            raise ValueError("Slice exceeds physical data width")
        chunks = {int(i, 16): int(v, 16) for i, v in re.findall(r"\.INIT_([0-9A-F]{2})\(256'h([0-9A-Fa-f]+)\)", config)}
        required = 64 if match.group(1) == "18" else 128
        if set(chunks) != set(range(required)):
            raise ValueError("Incomplete primitive INIT attributes")
        raw = sum(v << (256 * i) for i, v in chunks.items()).to_bytes(required * 32, "little")
        if extended:
            if (match.group(1), width, other, low, high, get("ram_ext_slice_begin"), get("ram_ext_slice_end")) != ("18", 18, 18, 0, 17, 18, 31):
                raise ValueError("Unsupported extended-port layout")
            parity_chunks = {int(i, 16): int(v, 16) for i, v in re.findall(r"\.INITP_([0-9A-F]{2})\(256'h([0-9A-Fa-f]+)\)", config)}
            if set(parity_chunks) != set(range(8)):
                raise ValueError("Incomplete parity initialization")
            parity = sum(v << (256 * i) for i, v in parity_chunks.items())
            connections = body[match.end():body.index(".CLKARDCLK", match.end())]
            addresses = re.findall(r"\.ADDR(?:ARDADDR|BWRADDR)\(\{([^}]+)\}\)", connections)
            # Require the observed A lower-half/B upper-half mapping explicitly.
            for port, expression in enumerate(addresses):
                tokens = expression.replace(" ", "").split(",")
                variable = [t for t in tokens if not t.startswith("1'b")]
                if len(variable) != 1 or tokens[-4:] != ["1'b0"] * 4:
                    raise ValueError("Unsupported extended address expression")
                head = tokens[:tokens.index(variable[0])]
                if head != (["1'b0"] if port == 0 else ["1'b1"]) + ["1'b0"] * (len(head)-1):
                    raise ValueError("Unsupported extended port address offset")
            if len(addresses) != 2:
                raise ValueError("Missing extended port connections")
            for address in range(first, min(last + 1, count)):
                word_index = address - first
                lower = int.from_bytes(raw[word_index*2:word_index*2+2], "little")
                parity_word = (parity >> (word_index*2)) & 3
                upper = int.from_bytes(raw[(word_index+512)*2:(word_index+512)*2+2], "little") & 0x3fff
                values[address] = lower | (parity_word << 16) | (upper << 18)
                masks[address] = (1 << 32) - 1
            cells += 1
            continue
        slice_mask = (1 << (high - low + 1)) - 1
        for address in range(first, min(last + 1, count)):
            bit = (address - first) * stride
            if bit + stride > len(raw) * 8:
                raise ValueError("Logical address exceeds primitive capacity")
            word = int.from_bytes(raw[bit // 8:bit // 8 + 5], "little") >> (bit % 8)
            mask = slice_mask << low
            decoded = (word & slice_mask) << low
            overlap = masks[address] & mask
            if (values[address] ^ decoded) & overlap:
                raise ValueError("Replicated RAM slices disagree")
            values[address] |= decoded
            masks[address] |= mask
        cells += 1
    if not cells:
        raise ValueError("No RAM primitives found")
    return values, masks, cells


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--netlist", type=Path, required=True)
    parser.add_argument("--mapping", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    modules = dict(re.findall(r"module\s+(\w+)\s*(.*?)endmodule", args.netlist.read_text(), re.S))
    args.output_dir.mkdir(parents=True, exist_ok=True)
    reports = []
    for entry in json.loads(args.mapping.read_text()):
        path = Path(entry["file"])
        expected = [int(token, 16) for token in path.read_text().split()]
        bits = entry["bits"]
        if not expected or any(v < 0 or v >= 2**bits for v in expected):
            raise ValueError(f"Invalid semantic parameter data: {path}")
        values, masks, cells = reconstruct(modules[entry["module"]], len(expected))
        for index, mask in enumerate(masks):
            stored_bits = mask.bit_length()
            if mask == 0 or mask != (1 << stored_bits) - 1 or stored_bits > bits:
                raise ValueError(f"Missing or noncontiguous data bits at {path}:{index}")
            # Vivado can remove redundant sign bits. Require explicit signed metadata.
            if stored_bits < bits and entry["signed"] and values[index] & (1 << (stored_bits - 1)):
                values[index] |= ((1 << bits) - 1) ^ mask
        mismatches = [i for i, (a, b) in enumerate(zip(values, expected)) if a != b]
        output = args.output_dir / path.name
        output.write_text("".join(f"{v:0{(bits+3)//4}X}\n" for v in values))
        reports.append({**entry, "elements": len(expected), "physical_cells": cells,
                        "mismatches": len(mismatches), "first_mismatch": mismatches[:1],
                        "expected_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                        "reconstructed_sha256": hashlib.sha256(output.read_bytes()).hexdigest()})
    result = {"netlist_sha256": hashlib.sha256(args.netlist.read_bytes()).hexdigest(), "roms": reports}
    (args.output_dir / "audit.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))
    raise SystemExit(int(any(report["mismatches"] for report in reports)))


if __name__ == "__main__":
    main()
