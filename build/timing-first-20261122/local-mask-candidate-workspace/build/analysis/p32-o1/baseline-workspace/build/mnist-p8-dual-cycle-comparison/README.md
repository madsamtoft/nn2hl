# MNIST P=8 dual-port cycle comparison

Simulated the exact archived ModelTop RTL from the two board builds using
Verilator 5.044. Model, parameter hashes, precision, P=8 and both sets of ROM
initializers were checked. The existing integer reference passed strict
provenance validation (16 expanded nodes, 44 hashed files, no missing guarantees).
No references or production sources were regenerated or changed.

| Measurement | Buffered baseline | Continuous pipeline |
|---|---:|---:|
| First inference, input through final output | 709,883 clocks | 536,887 clocks |
| Input loading | 98 clocks | 98 clocks |
| After input through final output | 709,785 clocks | 536,789 clocks |
| Second inference, immediately offered | 709,885 clocks | 536,889 clocks |
| Time at implemented 100 MHz, first inference | 7.09883 ms | 5.36887 ms |

Reduction: 172,996 clocks (24.37% fewer),
1.322x speedup.

Boundary: first offered input beat through the clock accepting the final output,
inclusive. Reset and one initial idle clock are excluded. Inputs are offered
without bubbles and outputs are always ready. Two consecutive inferences use
the same saved input_000.hex. Both designs match all ten saved outputs exactly,
including lane masks and the single final marker, and produce no trailing output.
The second inference includes two clocks waiting for ownership to return before
input acceptance.

This is pre-synthesis RTL simulation of the full tensor engine. UART transfer
time, host overhead and physical board execution are excluded. Time conversion
uses the 100 MHz clock met by both routed builds.

Sources and hashes: comparison-identity.json.
Harness: cycle_bench.cpp.
Raw measurements: before-results.jsonl and after-results.jsonl.
Executables: before/VModelTop and after/VModelTop; run from repository root.

For each RTL directory in comparison-identity.json, compile using:
verilator --cc --exe --build -j 2 --top-module ModelTop --threads 1 -Wno-fatal
--Mdir <absolute comparison directory>/<before or after>
<rtl directory>/ShengtengMiniTop.sv <rtl directory>/ParameterMemory.v
<rtl directory>/RamTdpWf.v <absolute comparison directory>/cycle_bench.cpp
