#!/usr/bin/env python3
"""Replay saved INT8 HEX tensors through an existing P=1 FPGATop RTL export.

Run from the repository root. This never elaborates or overwrites the RTL.
The companion bench observes the serial pins and accepted model transfers.
"""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rtl", type=Path, required=True)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--expected", type=Path, required=True)
    parser.add_argument("--work-dir", type=Path, required=True)
    parser.add_argument("--clock", type=int, default=100000000)
    parser.add_argument("--baud", type=int, default=115200)
    parser.add_argument("--repeat", type=int, default=2)
    parser.add_argument("--gap-cycles", type=int, default=0)
    parser.add_argument("--prefix-elements", type=int, default=16)
    parser.add_argument("--prefix-pause-cycles", type=int, default=0)
    parser.add_argument("--max-cycles", type=int, default=30000000)
    parser.add_argument("--streams", type=Path, help="Optional JSON list of {signal, expected, bits} accepted-stream probes")
    args = parser.parse_args()
    for value in (args.clock, args.baud, args.repeat, args.max_cycles):
        if value <= 0:
            parser.error("Clock, baud, repeat and cycle bound must be positive")
    if args.gap_cycles < 0 or args.prefix_pause_cycles < 0 or args.prefix_elements < 0:
        parser.error("Gap must be nonnegative")
    # These are transport files: each token must represent exactly one INT8 byte.
    counts = []
    for path in (args.input, args.expected):
        values = [int(token, 16) for token in path.read_text().split()]
        if not values or any(value < 0 or value > 255 for value in values):
            parser.error(f"Expected nonempty INT8 HEX data: {path}")
        counts.append(len(values))
    args.work_dir.mkdir(parents=True, exist_ok=True)
    rtl_files = [args.rtl.resolve(), args.rtl.with_name("ParameterMemory.v").resolve()]
    text = args.rtl.read_text()
    # Audit every reachable BlackBox's behavioral initialization before reset.
    modules = dict(re.findall(r"module\s+(\w+)\s*\((.*?)\nendmodule", text, re.S))
    probes = []
    parameters = []

    def visit(module, hierarchy):
        body = modules[module]
        for config, instance in re.findall(r"ParameterMemory\s*#\((.*?)\)\s*(\w+)\s*\(", body, re.S):
            filename = re.search(r'\.INIT_FILE\("([^"]+)"\)', config).group(1)
            width = int(re.search(r"\.DATA_WIDTH\((\d+)\)", config).group(1))
            depth = int(re.search(r"\.DEPTH\((\d+)\)", config).group(1))
            path = Path(filename).resolve()
            values = [int(token, 16) for token in path.read_text().split()]
            if len(values) != depth or any(v < 0 or v >= 2**width for v in values):
                raise ValueError(f"Invalid parameter width/depth: {path}")
            index = len(parameters)
            parameters.append(path)
            # File paths are SystemVerilog string literals, not shell commands.
            literal = json.dumps(str(path))
            probes.append(f"""
  reg [{width-1}:0] parameter_{index} [0:{depth-1}];
  initial begin
    $readmemh({literal}, parameter_{index});
    #1;
    for (integer j = 0; j < {depth}; j = j + 1)
      if ({hierarchy}.{instance}.mem[j] !== parameter_{index}[j])
        $fatal(1, "Parameter ROM mismatch: {hierarchy}.{instance} address %0d", j);
    $display("ROM PASS {hierarchy}.{instance}: {depth} x {width}");
  end
""")
        for child, instance in re.findall(r"^\s+(\w+)\s+(\w+)\s*\(", body, re.M):
            if child in modules:
                visit(child, f"{hierarchy}.{instance}")

    visit("FPGATop", "dut")
    if not parameters:
        raise ValueError("No reachable ParameterMemory instances found")
    probe_files = []
    if args.streams:
        probe_files.append(args.streams.resolve())
        for index, probe in enumerate(json.loads(args.streams.read_text())):
            signal = probe["signal"]
            if not re.fullmatch(r"dut(?:\.[A-Za-z_][A-Za-z_0-9]*)+", signal):
                raise ValueError(f"Invalid stream signal: {signal}")
            path = Path(probe["expected"]).resolve()
            bits = int(probe["bits"])
            values = [int(token, 16) for token in path.read_text().split()]
            if not values or bits <= 0 or any(v < 0 or v >= 2**bits for v in values):
                raise ValueError(f"Invalid stream reference: {path}")
            count = len(values)
            probe_files.append(path)
            probes.append(f"""
  reg [{bits-1}:0] stream_{index} [0:{count-1}];
  integer stream_count_{index} = 0, stream_errors_{index} = 0;
  initial $readmemh({json.dumps(str(path))}, stream_{index});
  always @(posedge clock) if (!dut.network_reset && cycle > 8 && {signal}_valid && {signal}_ready) begin
    if ({signal}_bits_data_0 !== stream_{index}[stream_count_{index} % {count}]) begin
      if (stream_errors_{index} == 0)
        $display("FIRST STREAM DIVERGENCE {signal} index=%0d cycle=%0d actual=%0d expected=%0d",
          stream_count_{index}, cycle, $signed({signal}_bits_data_0), $signed(stream_{index}[stream_count_{index} % {count}]));
      stream_errors_{index} = stream_errors_{index} + 1;
      errors = errors + 1;
    end
    stream_count_{index} = stream_count_{index} + 1;
  end
  always @(report_results) $display("STREAM {signal} accepted=%0d mismatches=%0d", stream_count_{index}, stream_errors_{index});
""")
    (args.work_dir / "parameter_probes.svh").write_text("".join(probes))
    files = set(rtl_files + parameters + probe_files + [args.input.resolve(), args.expected.resolve(), Path(__file__).resolve(), Path(__file__).with_name("fpga_uart_tb.sv").resolve()])
    manifest = {
        "arguments": {key: str(value) if isinstance(value, Path) else value for key, value in vars(args).items()},
        "sha256": {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(files)},
        "cycles_per_bit": int(args.clock / args.baud + 0.5),
        "reference_status": "explicit input files; no historical vector attestation implied",
    }
    (args.work_dir / "simulation.json").write_text(json.dumps(manifest, indent=2) + "\n")
    executable_dir = (args.work_dir / "obj").resolve()
    command = ["verilator", "--binary", "--timing", "--assert", "-Wno-fatal",
               "--output-split", "0", "--top-module", "fpga_uart_tb",
               "--Mdir", str(executable_dir), f"-I{args.work_dir.resolve()}",
               str(Path(__file__).with_name("fpga_uart_tb.sv").resolve()), *map(str, rtl_files)]
    with (args.work_dir / "compile.log").open("w") as log:
        subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True)
    command = [str(executable_dir / "Vfpga_uart_tb"),
               f"+INPUT={args.input.resolve()}", f"+EXPECTED={args.expected.resolve()}",
               f"+CAPTURE={(args.work_dir / 'uart-output.hex').resolve()}",
               f"+INPUTS={counts[0]}", f"+OUTPUTS={counts[1]}",
               f"+CPB={manifest['cycles_per_bit']}", f"+REPEAT={args.repeat}",
               f"+GAP={args.gap_cycles}", f"+PREFIX={args.prefix_elements}",
               f"+PAUSE={args.prefix_pause_cycles}", f"+MAX_CYCLES={args.max_cycles}"]
    with (args.work_dir / "run.log").open("w") as log:
        result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT)
    print((args.work_dir / "run.log").read_text(), end="")
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
