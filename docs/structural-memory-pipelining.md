# Structural memory pipeline comparison

Version 32 met the Mini 100 MHz timing gate at all three representative
configurations with zero total negative slack. Relative to the single-stage
baseline (v29), execution cycles were unchanged at P4 and increased by three
at P16 and P32. P4 gained setup margin. At higher parallelism the main
costs were additional flip-flops and lower setup margin.

| Configuration | Added read / write clocks | v32 execution cycles | v32 WNS (ns) | Δ WNS (ns) | Δ LUTs | Δ FFs | Δ slices |
|---|---:|---:|---:|---:|---:|---:|---:|
| P4 single-port | 1 / 1 | 28,681 | 1.410 | +0.173 | −4 | 0 | −12 |
| P16 single-port | 4 / 3 | 17,955 | 0.600 | −0.307 | +3,319 | +4,884 | +1,487 |
| P32 dual-port | 5 / 3 | 19,307 | 0.395 | −0.274 | −3,427 | +10,669 | +93 |

The latency columns count optional clocks above the mandatory memory path.
All deltas compare v32 with v29 at the same geometry. BRAM and DSP counts
were unchanged. The P4 and P16 v32 runs reproduced v31's measured timing,
critical paths and utilization. The P32 revision recovered 2,760 cycles
from v31 and cleared its unused-net warning.

## Matched runs

The eight P4 and P16 runs use `simple_mnist_int8`, single-port activation banks,
`PIPELINING=1`, four fabric slots, 32/24 fractional bits, batch one and
the quantized UART interface at 1 Mbaud. The board top is `ShengtengMiniTop`
on `xc7a200tfbv484-2` with the production 50→100 MHz PLL, Mini XDC,
clock IP and async I/O Tcl. Vivado 2026.1 build 6511674 ran the project
flow with four threads and default synthesis, optimization, placement,
physical optimization and routing directives. No board was programmed
for these comparisons.

The preserved local root is `build/structural-EngFC5zn/`. The `base` snapshot
uses commit `444e132e28450dd44af083c51a4b64bd574af375`. The `trial` snapshot
contains v30. The `v31` and `v32` snapshots preserve successive read schedules.
Each directory below includes `rtl/memory-pipeline.json`,
`rtl/identity.json`, and `vivado/board/` with reports, checkpoints, logs and
the build receipt. The SHA-256 values for the RTL identity, both checkpoints
and bitstream matched all eight receipts. The model, parameter hashes,
precision, board settings and constraint files matched across runs. Both
v31 and v32 used the same RTL hashes as their independent board elaborations.

| P | Version | Run under the local root | RTL identity SHA-256 prefix |
|---:|---|---|---|
| 4 | v29 | `base/build/manual-p4-GCrlAVZ5` | `922754f7e8e9` |
| 4 | v30 | `trial/build/manual-p4-JoYjvArR` | `118ad37fe2cb` |
| 4 | v31 | `v31/build/manual-p4-2mZF55Dv` | `bcd273e16a43` |
| 4 | v32 | `v32/build/case-p4-dual0-NPQ8c9pe` | `83c601573eaf` |
| 16 | v29 | `base/build/manual-p16-4oerWHn1` | `62b91452d00b` |
| 16 | v30 | `trial/build/manual-p16-cxlt9VZA` | `cc5758e7bff3` |
| 16 | v31 | `v31/build/manual-p16-fPLbc4Wn` | `143e86f5c340` |
| 16 | v32 | `v32/build/case-p16-dual0-bx6S79Kg` | `5ddfc3b979aa` |

## Simulation and throughput

Verilator ran saved vectors 0 and 1 against the same integer reference
manifest (SHA-256 prefix `8a6a702a1858`). Both produced the same execution
cycle count per configuration. The two transaction counts include input
and output handshakes. The rates below assume 100 MHz and exclude UART
transfer time. They divide 100 million by execution cycles or the mean
transaction cycles, respectively. P1 and P2 have simulation evidence only.
None of these rates measures on-board throughput.

| P | Version | Execution cycles | Transaction cycles | Execution/s | Transactions/s |
|---:|---|---:|---:|---:|---:|
| 1 | v31, v32 | 102,803 | 103,600 / 103,599 | 972.7 | 965.3 |
| 2 | v31, v32 | 58,243 | 58,651 / 58,652 | 1,716.9 | 1,705.0 |
| 4 | v29 | 28,681 | 28,890 / 28,891 | 3,486.6 | 3,461.3 |
| 4 | v30 | 28,681 | 28,890 / 28,891 | 3,486.6 | 3,461.3 |
| 4 | v31 | 28,681 | 28,890 / 28,891 | 3,486.6 | 3,461.3 |
| 4 | v32 | 28,681 | 28,890 / 28,891 | 3,486.6 | 3,461.3 |
| 16 | v29 | 17,952 | 18,017 / 18,018 | 5,570.4 | 5,550.2 |
| 16 | v30 | 20,715 | 20,783 / 20,784 | 4,827.4 | 4,811.5 |
| 16 | v31 | 17,955 | 18,021 / 18,022 | 5,569.5 | 5,548.9 |
| 16 | v32 | 17,955 | 18,021 / 18,022 | 5,569.5 | 5,548.9 |

Version 31 recovers 2,760 execution cycles at P16. The remaining difference
from v29 is three execution cycles (+0.017%) and four transaction cycles.
The source logs are `baseline-p{4,16}-model.log`, `trial-p{4,16}-model.log`,
`v31-model.log` and `v32-model.log` under the local root.

## Routed timing and resources

| P | Version | WNS (ns) | TNS (ns) | WHS (ns) | LUTs | FFs | Slices | BRAM tiles | DSPs |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 4 | v29 | 1.237 | 0 | 0.058 | 4,083 | 3,301 | 1,559 | 24 | 12 |
| 4 | v30 | 1.410 | 0 | 0.068 | 4,079 | 3,301 | 1,547 | 24 | 12 |
| 4 | v31 | 1.410 | 0 | 0.068 | 4,079 | 3,301 | 1,547 | 24 | 12 |
| 4 | v32 | 1.410 | 0 | 0.068 | 4,079 | 3,301 | 1,547 | 24 | 12 |
| 16 | v29 | 0.907 | 0 | 0.058 | 37,654 | 11,124 | 10,910 | 27 | 30 |
| 16 | v30 | 0.243 | 0 | 0.061 | 41,544 | 15,950 | 12,712 | 27 | 30 |
| 16 | v31 | 0.600 | 0 | 0.072 | 40,973 | 16,008 | 12,397 | 27 | 30 |
| 16 | v32 | 0.600 | 0 | 0.072 | 40,973 | 16,008 | 12,397 | 27 | 30 |

Relative to v29, v32 at P4 saved four LUTs and 12 slices with unchanged FFs.
At P16 it added 3,319 LUTs (+8.8%), 4,884 FFs (+43.9%) and 1,487 slices
(+13.6%). The P16 read engine added 5,834 LUTs and 2,490 FFs. The write
engine saved 2,681 LUTs and added 2,436 FFs. BRAM and DSP use stayed fixed.
Compared with v30 at P16, v31 recovered 0.357 ns of setup margin and saved
571 LUTs and 315 slices at a cost of 58 FFs. One placement per version
leaves run-to-run variability unmeasured.

The generated `clk_out1_nn2hl_clock_wizard` group had zero setup and hold
failures. Total hold slack was zero and worst pulse-width slack was
3.870 ns throughout. All eight route status reports show zero routing
errors. Timing checks found no unclocked, multiply clocked or unconstrained
internal endpoints. The reports still flag critical CDC-1 at the existing
UART RX false path into `rxMeta_reg`, and CDC-9 identifies the synchronized
reset. DRC warnings include configuration voltage, DSP pipelining, RAM
asynchronous controls and a reporting limit. Methodology warnings include
LUT-driven asynchronous reset, RAM timing and address collision. Timing
gate success alone does not establish CDC or physical board signoff.

## Path diagnosis and revised schedule

At P4 all versions have single-level bank selection and write command
delivery. The v29 worst path connected MAC ownership to an accumulator
input (5.580 ns data delay). All three structural versions had the same worst
path from reset release to Conv replay selection (8.248 ns).
At P16 the v29 path ran from executor state to response
delivery enable (8.555 ns, eight levels). In v30 it ran from
`requests_2_address_10_reg[6]` through the earlier-lane comparisons,
`representatives_2_10` and the local winner mux into `r_79_reg[10]`.
The emitted RTL maps the endpoint to the leaf payload register in
`PipelineNetwork.readPriority`. Routing accounted for 7.106 ns of the
9.594 ns data path, with 11 logic levels.

Version 31 registers the first enabled occurrence of each address in
classification and branches those flags to local port groups. Initialization
and classification use the same immutable request in parallel. On this P16
geometry, one partial reduction overlaps the synchronous return. The
existing slot remains reserved until the assembled response is consumed.
See the [schedule and ownership rules](architecture.md#automatic-architectural-pipelining).

The P16 worst path in v31 and v32 runs from `sharedRequant_7_0/roundingInput_reg`
to stage 1's lane 7 result queue RAM. It has 12 logic levels, including
seven CARRY4s, and an 8.647 ns delay split between 2.774 ns of logic and
5.873 ns of routing. The ten active 8-bit outputs total 80 bits, below
the existing 128-bit result-delivery budget. The path met timing, so this
comparison retains the original budget. The worst-path report alone cannot
quantify the new slack on v30's specific memory path.

## Version 31 verification

Both P4 and P16 board tops elaborated and passed structural identity checks.
P4 has one added read clock and one added write clock. P16 initializes two
lane groups concurrently, registers two copies of each representative flag,
and selects each port in two levels. Its two-level response reduction overlaps
one return clock. The resulting additional latency is four clocks for reads
and three for writes. Both keep four fabric reservations.

The 41 focused Scala checks passed (`v31-check.log`, `v31-mem.log`,
`v31-dual.log`). Coverage includes disabled planner decisions, a three-level
128-input selector under stalls, split RAM returns during simultaneous
retirement and refill, 288-tap replay, packet backpressure and independent
mirrored destinations. The P16 single-port test issued 256 physical writes
over 16 consecutive issue clocks. The P32 dual-port sparse conflict test
committed 84 writes with 60 input stalls. These are simulation checks.
All 263 Python tests and all six pipelined P4 node tests passed
(`v31-identity-check.log` and `v31-disabled-rtl.log`).

With `PIPELINING=0`, both v29 and v31 passed both saved P4 vectors with
zero optional stages, 28,622 execution cycles and 28,829 / 28,830 transaction
cycles (`base-disabled.log` and `v31-disabled.log`). The two elaborated
board tops have identical port lists and register declarations across all
66 module definitions. Generated names, source locations and combinational
expressions differ, including the equivalent OR reduction of the RAM return
flags. This check covers the selected geometry and is not formal equivalence.

The two completed v31 runs used the individual commands below from the
repository root. Each invocation prints fresh log and report paths.

```bash
bash build/structural-EngFC5zn/run-v31.sh 4
bash build/structural-EngFC5zn/run-v31.sh 16
```

## P32 dual-port comparison

The same two saved vectors passed with 32 lanes, 16 dual-port banks, four
slots and `PIPELINING=1`. The rates below use simulation cycles and 100 MHz.

| Version | Added read / write clocks | Execution cycles | Transaction cycles | Execution/s | Transactions/s |
|---|---:|---:|---:|---:|---:|
| v29 | 5 / 2 | 19,304 | 19,346 / 19,347 | 5,180.3 | 5,168.9 |
| v31 | 7 / 3 | 22,067 | 22,112 / 22,113 | 4,531.7 | 4,522.3 |
| v32 | 5 / 3 | 19,307 | 19,350 / 19,351 | 5,179.5 | 5,167.8 |

Version 31 took 2,763 more execution cycles (+14.3%), reducing projected
execution throughput by 12.5%. The plan uses two preparation clocks for
row classification, two for port selection, one for RAM-return distribution
and two for response delivery. The single partial reduction cannot cover
the two clocks from issue to assembly, so delivery uses the arrival mask.
The single-port P16 overlap therefore does not apply. The model logs
`base-p32-dual-model.log` and `v31-p32-dual-model.log` give aggregate cycles
and do not isolate the stall contribution of each boundary.

All three P32 builds met the same 100 MHz timing gate. The RTL identity hashes,
post-synthesis and routed checkpoints, and bitstreams matched the receipts.
The model, parameter hashes, precision, constraints, tool build and four-thread
settings matched. The v32 RTL hashes also matched the independent board
elaboration. The builds are preserved under the same local root.

| Version | Run | RTL identity SHA-256 prefix |
|---|---|---|
| v29 | `base/build/case-p32-dual1-0rpdEtek` | `50da0a167ca2` |
| v31 | `v31/build/case-p32-dual1-acs9XiXQ` | `c869240fb771` |
| v32 | `v32/build/case-p32-dual1-kslrcQbS` | `74161b1ff2df` |

| Version | WNS (ns) | TNS (ns) | WHS (ns) | LUTs | FFs | Slices | BRAM tiles | DSPs |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| v29 | 0.669 | 0 | 0.068 | 59,559 | 20,596 | 16,964 | 35 | 30 |
| v31 | 0.609 | 0 | 0.041 | 60,204 | 31,704 | 18,507 | 35 | 30 |
| v32 | 0.395 | 0 | 0.045 | 56,132 | 31,265 | 17,057 | 35 | 30 |

At P32, v31 lost 0.060 ns of setup margin and added 645 LUTs (+1.1%),
11,108 FFs (+53.9%) and 1,543 slices (+9.1%). The read engine added
6,375 LUTs and 6,232 FFs. The write engine saved 6,520 LUTs and added
4,868 FFs.

Compared with v31, v32 saved 4,072 LUTs, 439 FFs and 1,450 slices while
recovering 2,760 cycles. Setup margin decreased by 0.214 ns. Against v29,
v32 used 5.8% fewer LUTs, 51.8% more FFs and 93 more slices (+0.5%).
The read engine added 2,106 LUTs and 5,797 FFs relative to v29. The write
engine saved 5,578 LUTs and added 4,868 FFs. BRAM and DSP use stayed fixed.
The LUT saving did not translate into a smaller slice footprint.

The v29 worst path connected executor state to `writes/commandFinal_reg`
through seven logic levels (9.214 ns, including 7.716 ns routing). The
v31 worst path connected `modelReset_reg` to UART transmitter
`shift_reg[1]` through one LUT (9.286 ns, including 8.802 ns routing).
In v32 the worst path starts at executor `state_reg[1]` and ends at the
enable of stage 0's lane 7 Conv weight RAM. It traverses four LUTs in
9.297 ns. Routing takes 8.312 ns (89.4%), including 2.818 ns on the
two-load `fires_7` net. The worst hold path is between address-tag
registers in the read engine and meets hold by 0.045 ns.
The reports identify different worst paths and do not establish how much
slack changed on the original write path.

All three routes have zero routing errors, zero total hold slack, 3.870 ns
worst pulse-width slack and no unconstrained internal endpoints. UART
and reset exceptions, the critical UART RX CDC-1 finding and missing I/O
delays remain. All three builds report RAM timing, DSP pipelining, asynchronous
control and configuration warnings. V31 also reports RTSTAT-10 for 32 nets
with no routable loads. The listed nets are preserved representative flags
for upper lanes. RTSTAT-10 is absent from the v32 routed DRC report and
build log. No timing exceptions or clock/reset constraints changed.

## Version 32 schedule

The address-tag tree and port selector now share the same first enabled
occurrence of each full address. The winning lane supplies its own tag.
At P32 dual-port this overlaps the second tag clock with the first selection
clock. Concurrent completion reduction saves a second clock by tracking
issue while data returns. One slot-local completion bit aligns with the
last RAM capture. The five added read clocks and three added write clocks
use the original four reservations. Port-local distribution now qualifies
copies by bank prefix so unreachable copies can be optimized away.

Both P32 vectors passed at 19,307 execution cycles, recovering 2,760
cycles from v31 and leaving three cycles above v29 (+0.016%). The two
P1, P2, P4 and P16 single-port vectors also passed with the same execution
and transaction cycles as v31. See `v32-p32-dual-model.log` and
`v32-model.log`. No v32 resource or timing result is inferred from v31.

All 34 focused Scala tests passed (`v32-check.log`, `v32-dual.log`).
After adding two report tests, all 265 Python tests passed
(`v32-report-tests.log`). In the 16-bit P32 dual-port memory test
all 32 uncontested transactions returned in eight clocks each, matching the
three mandatory clocks plus five planned clocks. Nine stalled packets with
disabled copies and duplicates across selector groups produced exactly 54
physical reads. Independent board RTL elaborations and identity checks
passed at P4, P16 and P32 dual-port (`v32-rtl.log`). The P32 emitted RTL
now has distinct bank-prefix logic at each representative branch. The
number of `dont_touch` attributes dropped from 407 to 151, which only
describes the RTL and does not predict physical FF savings.

## Accepted version for final synthesis

Version 32 is accepted for final synthesis. Use `PIPELINING=1` to select
it in this revision. The default `PIPELINING=0` keeps the unpipelined path.
The v29 single-stage baseline is preserved for historical comparison.

The representative comparison is complete. P16 single-port had the best
projected throughput of these three configurations on this model. P32
dual-port changed both lane count and port mode, so this comparison cannot
isolate their individual effects. The 11 builds cover one model with one
placement per version and configuration. They establish neither a general
frequency improvement nor board-level verification.

## Reproducing the comparison

The local script takes version, parallelism and dual-port mode. It builds
one configuration in a fresh directory and prints the log and report paths.
It does not program the FPGA. These were the three v32 runs.

```bash
bash build/structural-EngFC5zn/run-case.sh v32 4 0
bash build/structural-EngFC5zn/run-case.sh v32 16 0
bash build/structural-EngFC5zn/run-case.sh v32 32 1
```

To regenerate the 11-run summary from the saved evidence without invoking
Vivado, run the following in Bash from the repository root. The summary
reads the plan from the RTL identity matched to each build receipt. Archived
v29 identities contain boundary names and latencies but no structural trees.

```bash
d=build/structural-EngFC5zn
out=$(mktemp -d "$d/summary-XXXXXXXX")
python3 -B logs/vivado_summarize.py --markdown "$out/builds.md" --runs \
  "$d"/{base,trial,v31}/build/manual-p* \
  "$d"/{base,v31}/build/case-p32-dual1-* \
  "$d"/v32/build/case-p*-dual?-* > "$out/builds.csv"
```

## Individual synthesis commands

The local `build/structural-EngFC5zn/matrix/commands-v32.txt` lists 85
individual v32 builds. Choose the desired configuration and run its line
from the repository root. The list covers the repository's eight models,
P1 through P32 in powers of two, and both port modes where supported.
It skips dual-port P1 and the three v32 configurations already measured.
The original paired list in `matrix/commands.txt` remains available for
optional baseline comparisons.

Each line invokes `matrix/run-one.sh` with version, model, parallelism and
dual-port mode. The script prints the log and report paths, runs one
`fpga-build` in a fresh directory, and preserves failures. It does not
program the device. `matrix/models.json` records the model and parameter
hashes. The v29 and v32 comparison directories are separate from all 11
completed builds.
