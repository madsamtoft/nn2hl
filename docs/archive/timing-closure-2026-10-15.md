# MNIST 100 MHz timing closure — 15 October 2026

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

**Retained: Linear weight-response registration.** MNIST meets the existing
10 ns internal setup constraint with routed WNS **+0.090 ns**, TNS **0**,
and no setup, hold or pulse-width violations. Exact integer and protocol
checks pass. Model execution is **4,783,617 clocks**, baseline +138
(0.002885%); routed cost is +9 LUTs and +8 FFs, with BRAM/DSP unchanged.
The full design is **not fully constrained** at RESET/RX/TX, so this is
internal 100 MHz timing closure, not complete external-interface/board signoff.

| Measured configuration | WNS ns | TNS ns | LUTs | FFs | Model clocks | Decision |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Retained DSP baseline | −0.551 | −8.485 | 2,424 | 1,680 | 4,783,479 | Starting point |
| 1: Linear response register | +0.090 | 0 | 2,433 | 1,688 | 4,783,617 | **Retained** |
| 2: response + shifted divider | −0.006 | −0.006 | 2,408 | 1,688 | 4,783,617 | Rejected setup regression |
| 3: response + output/input overlap | +0.046 | 0 | 2,454 | 1,688 | 4,783,481 | Preserved; lower WNS/more LUTs than 1 |
| 4: overlap + shifted divider | +0.047 | 0 | 2,409 | 1,688 | 4,783,481 | Preserved; 0.043 ns less WNS than 1 |

All routes use 179 BRAM tiles and 19 DSPs. Candidate 4 is a documented
lower-cost 100 MHz alternative: 136 fewer model clocks and 24 fewer LUTs
than candidate 1, at 43 ps less setup margin. The instruction to reject
worse routed timing is applied relative to the accepted candidate, so it
is preserved rather than selected. No claim of universal cycle/resource
optimality is made. Each configuration has one comparable default route;
this is not a placement-variability study.

The selected source has been restored exactly from candidate 1; rejected
source variants, their schedules, checks and checkpoints remain available
for review. Final RTL regeneration is byte-checked against that measured
FPGA RTL. The detailed diagnosis and experiment records follow.


Continuation of [the retained FC1/MAC optimization](linear-fc1-optimization-2026-10-15.md).
Evidence: vivado/build/closure_20261015 (`vivado/build/closure_20261015`; historical path).
Baseline is the preserved `fc1_mac_20261015/candidate2_dsp/board/post_route.dcp`,
not a new placement. The baseline was reopened using Vivado 2026.1 build 6511674
and every failing endpoint was queried (`-max_paths 10000 -nworst 1`).

## Baseline diagnosis

All 27 setup-failing endpoints fall into three cones. The full ranked report,
including every logic/routing contribution, is in
all_failing_endpoints.rpt (`vivado/build/closure_20261015/baseline/analysis/all_failing_endpoints.rpt`; historical path)
and violations.json (`vivado/build/closure_20261015/baseline/violations.json`; historical path).

| Cone | Failing endpoints | Worst slack ns | Data delay ns | Logic ns | Routing ns | Levels |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| FC1 parameter BRAM → MAC DSP B | 18 | −0.551 | 6.755 | 3.545 | 3.210 | 3 |
| Softmax divider → rounded result | 3 | −0.437 | 10.394 | 3.441 | 6.953 | 17 |
| Executor state → activation write address | 6 | −0.178 | 9.510 | 1.510 | 8.000 | 8 |

FC1 starts at `network/executor/stage_10/linear/weightMem/data_reg_8_4/CLKARDCLK`
and ends at `network/executor/stage_10/linear/mac/accumulator_reg/B[4]`.
`ParameterMemory.v` performs an enabled synchronous ROM read; Linear passes
`Mux(operands.laneValid(0), weightRead, 0.S)` to MAC, whose original signed
8×8 product is sign extended and accumulated modulo 2^32. The RAM output
registers are disabled (`DOA_REG=DOB_REG=0`); MAC has AREG=1, BREG=0,
MREG=0, PREG=1. The B-input setup requirement includes the unregistered
multiply/ALU, so the reported data delay alone is not the full clock budget.
The same MAC helper is used by two Conv and two Linear operators; the large
FC1 ROM is the only currently failing MAC cone. The planned experiment is
Linear-only and leaves Conv and the shared memory BlackBox unchanged.

Softmax starts at `network/executor/stage_15/softmax/dividers_0/bitIndex_reg[4]/C`
and ends at its `result_reg[5]/D` (also bits 6 and 7 fail). Both endpoints
are fabric FDREs; no BRAM/DSP registers are in this cone.
`DivideRoundEven` dynamically selects `numeratorReg(bitIndex)`, compares and
subtracts the denominator, forms `nextRemainder`, then compares twice that
remainder and increments the quotient for ties-to-even rounding, all in
its final iteration. `quotientReg.bitSet(bitIndex, subtract)` adds another
dynamic selection/decode. This helper is instantiated by Softmax only;
Requantize's separate fixed-point arithmetic is not the failing cone.

The address cone starts at `network/executor/state_reg[0]/C` and ends at
`network/executor/handler/memoryB/ram_reg_0_15/ADDRBWRADDR[3]`.
ModelExecutor sets write address to zero by default, then selects the shared
WindowControl output under `running = execute && selected` for each Conv.
MemoryHandler forwards this to TensorMemory, where
`Mux(writeLayout.enabled, layout.address, written)` chooses addressed versus
packed writes. Write enables already guard acceptance; the registered
`addressed` configuration identifies the layout. Both Conv stages share the
same WindowControl address, so state/stage gating of this address is redundant.
The destination BRAM samples its address on the write edge; its optional
read-output register cannot shorten this input path. All activation BRAM
DOA_REG/DOB_REG values are zero. This selection/storage cone is shared by all
stages, with addressed writes enabled only for Conv and packed writes for
other operators.

Ranked baseline endpoints below are relative to `network/executor/`.

| Rank | Slack ns | Startpoint | Endpoint |
| --- | ---: | --- | --- |
| 1 | -0.551 | `stage_10/linear/weightMem/data_reg_8_4/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[4]` |
| 2 | -0.528 | `stage_10/linear/weightMem/data_reg_0_1/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[1]` |
| 3 | -0.480 | `stage_10/linear/weightMem/data_reg_0_0/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[0]` |
| 4 | -0.459 | `stage_10/linear/weightMem/data_reg_10_2/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[2]` |
| 5 | -0.457 | `stage_10/linear/weightMem/data_reg_8_3/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[3]` |
| 6 | -0.449 | `stage_10/linear/weightMem/data_reg_8_5/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[5]` |
| 7 | -0.437 | `stage_15/softmax/dividers_0/bitIndex_reg[4]/C` | `stage_15/softmax/dividers_0/result_reg[5]/D` |
| 8 | -0.393 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[16]` |
| 9 | -0.385 | `stage_15/softmax/dividers_0/bitIndex_reg[4]/C` | `stage_15/softmax/dividers_0/result_reg[6]/D` |
| 10 | -0.371 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[12]` |
| 11 | -0.371 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[13]` |
| 12 | -0.371 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[14]` |
| 13 | -0.371 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[15]` |
| 14 | -0.352 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[11]` |
| 15 | -0.352 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[9]` |
| 16 | -0.350 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[8]` |
| 17 | -0.341 | `stage_15/softmax/dividers_0/bitIndex_reg[4]/C` | `stage_15/softmax/dividers_0/result_reg[7]/D` |
| 18 | -0.338 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[7]` |
| 19 | -0.302 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[10]` |
| 20 | -0.289 | `stage_10/linear/weightMem/data_reg_4_6/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[6]` |
| 21 | -0.204 | `stage_10/linear/weightMem/data_reg_2_7/CLKARDCLK` | `stage_10/linear/mac/accumulator_reg/B[17]` |
| 22 | -0.178 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_15/ADDRBWRADDR[3]` |
| 23 | -0.076 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_15/ADDRBWRADDR[5]` |
| 24 | -0.041 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_4/ADDRBWRADDR[9]` |
| 25 | -0.024 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_12/ADDRBWRADDR[9]` |
| 26 | -0.009 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_12/ADDRBWRADDR[3]` |
| 27 | -0.006 | `state_reg[0]/C` | `handler/memoryB/ram_reg_0_8/ADDRBWRADDR[11]` |

## Response registration schedule

The complete pre-implementation cycle-level schedule and hypothesis (`vivado/build/closure_20261015/candidate1_weight_response/hypothesis.md`; historical path)
accounts for one-cycle enabled parameter reads, simultaneous previous-MAC
commit/next-feature acceptance, held activation and metadata, bias, address
updates, invalid lanes, final drain, stalls and reset. It preserves II=2;
a fully driven standalone operator adds one clock per output group.
Full-model latency is measured separately.

## Constraints and reproducibility

The unchanged global board XDC constrains 10 ns `sys_clk` on `FPGA_CLK`.
There are no missing clocks, unconstrained internal endpoints, loops,
generated clocks, timing exceptions, or bus-skew constraints. Baseline hold
and pulse width pass. RESET and UART1_RX have no input delay; UART1_TX has
no output delay. `report_cdc` explicitly skips unconstrained input ports,
so its safe summary does not validate RX or reset synchronization. No
exceptions, relaxed clocks, I/O exclusions, or DRC waivers are added here.
CFGBVS/CONFIG_VOLTAGE remains unspecified. These are signoff limitations,
not arithmetic optimization opportunities.

All candidates reuse the saved seed-42 integer manifest (SHA-256
`ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7`),
its one vector per node/model, precision 32/24, batch 1 and P=1. ONNX,
JSON and all parameter hashes were checked against the manifest. Input,
output, node-vector and BlackBox resource hashes are saved in
shared-identities.json (`vivado/build/closure_20261015/shared-identities.json`; historical path).
References and models were not regenerated; the baseline's one-unit
integer/original-ONNX discrepancy is unchanged and is not hidden by a tolerance.

The retained MAC changes were committed concurrently as `89afaed` during
initial inspection. Their diff and both initial working state and source
snapshots are preserved; no measured hardware difference is attributed to
this bookkeeping change. Each candidate preserves source, diff, RTL,
commands/configuration, logs, reports and checkpoints independently.

## Candidate 1: Linear weight-response register

The minimal change adds an enabled 8-bit weight-response register and a
resettable pending pulse. MAC commits on the following read clock while
operands/first/lane/last remain held; a final drain state prevents exposing
an incomplete sum. Parameter counters and read/bias requests keep their
original phases. The lane-valid weight-zero mux is unnecessary when MAC
commit is disabled for invalid lanes and is removed from this candidate.
No arithmetic widths, biases, products, accumulator wrapping or references
change. It applies to both Linear stages, with no workload-specific condition.

The original nine focused suites pass 37/37 tests. A separate new regression
passes reset during response, pending/commit and held-output phases for
singleton and non-power-of-two Linear configurations; subsequent stalled
three-tensor runs verify restart. All 12 Conv parameter trace fingerprints
match the retained baseline. All eight Linear traces match the predeclared
one-drain-clock schedule, rather than being incorrectly required to match
the old final-output timing.

All 16 MNIST nodes and the full model pass exact integer comparison against
the unchanged saved vector. FC1 measures 806,341 clocks (+128), FC2 2,723
(+10); every other node is unchanged. ModelTop measures 4,783,617 clocks
(+138, 0.002885%). The boundary is one initial idle clock, input transfers,
and receive loop through the last accepted output; UART is excluded.
Two saved-FPGA-RTL UART transactions pass all ten output bytes with no bridge
fault, including serializer backpressure and restart without reset. Each
request/response measures 11,675,541 clocks (+138), including the 868-clock
final guard. Final model-input acceptance to first output measures 4,782,823
clocks (+138). These are simulation clocks, not board measurements.

Synthesis uses 2,404 LUTs, 1,659 fabric FFs, 179 BRAM tiles and 19 DSPs;
routed resources and acceptance are recorded below.

## Candidate 2: fixed-shift restoring divider

The unchanged divider first passed a new independent integer oracle over
8,699 quotients, including exhaustive 8-bit numerators/5-bit denominators,
rounding ties, singleton widths, wider denominators, and MNIST's 33/30/8
widths. Tests also check the exact numeratorWidth-iteration latency,
one-clock valid pulse, retained result, ignored busy starts and reset.
The candidate then replaces dynamic numerator bit selection with the fixed
MSB of a shifting numerator register, and dynamic quotient bitSet with a
left shift plus appended comparison bit. Original register widths and
iteration count, remainder algorithm, final rounding and protocol are
unchanged. It adds no source registers or pipeline stages.

All 51 focused tests pass, including the same 8,699 exact quotients and
Softmax tests, MAC, Linear, parameter schedules/reset, memory, and protocol
suites. MNIST and routed results are recorded below once complete.

## Candidate 1 routed result and register inference

Candidate 1 closes the existing 10 ns internal setup constraint with
WNS +0.090 ns and TNS 0 (0/9,089 failing endpoints). WHS is +0.051 ns,
THS 0; pulse-width slack is +4.500 ns with zero violations. All 5,328
routable nets are routed with zero routing errors. Routed resources are
2,433 LUTs (+9), 1,688 FFs (+8), 179 BRAM tiles (unchanged) and 19 DSPs
(unchanged). This is accepted against the retained routed baseline;
no positive slack is inferred from synthesis estimates.

Synthesis logs explicitly absorb both Linear weightReg registers into DSPs.
Default physical optimization then extracts FC1's eight B input bits into
fabric FDREs marked `PHYS_OPT_MODIFIED = DSP_REGISTER_OPT`; see the mapped
netlist and Physopt 32-457/report table. FC1's final MAC is AREG=1, BREG=0,
MREG=0, PREG=1, with the new fabric response register before B. FC2 retains
AREG=1, BREG=1, MREG=0, PREG=1. No new BRAM output registers are inferred:
DOA_REG/DOB_REG remain zero. Therefore the absence of a direct FC1 BRAM→DSP
path after routing means an intervening fabric register, not a removed or
unconstrained dependence. There is still only one shared MAC per Linear.

The new worst overall path is
`network/executor/stage_2/requant/integerReg_reg[1]/C` →
`network/executor/handler/memoryA/ram_reg_0_1/DIADI[0]`, +0.090 ns:
9.536 ns data delay (3.414 ns logic, 6.122 ns routing), 11 levels.
This is a requantized-data-to-write-data cone, distinct from the baseline's
write-address failure. FC1's current worst internal path is its address
register `weightAddress_reg[11]_rep__0/C` →
`weightMem/data_reg_5_5/ADDRARDADDR[11]`, +0.299 ns (8.841 ns data,
0.456 ns logic, 8.385 ns routing). Softmax's unchanged divider cone now
has +0.496 ns worst slack. Those latter gains are placement/routing effects;
no source optimization of Softmax or memory selection is attributed to
candidate 1. The first route is preserved independently before candidate 2.

The small positive margin is a result for one comparable default route,
not a placement-variability study. The same-clock slack-derived frequency
estimate is 100.91 MHz; no physical board frequency measurement was made.

Candidate 2 passes all 16 nodes and the complete model at the same
4,783,617 clocks. Both saved-RTL UART transactions pass at 11,675,541 clocks
with the same 4,782,823-clock final-input-to-first-output measurement.
Its routed timing/resource comparison is recorded below.

## Address-selection alternative

The source-level reason for redundant address gating and a minimal direct
shared-controller alternative are recorded in
alternatives/write_address/hypothesis.md (`vivado/build/closure_20261015/alternatives/write_address/hypothesis.md`; historical path).
It requires no register or cycle changes, but has not been implemented or
claimed as an improvement. Candidate 1 already resolves all six original
address failures under the unchanged constraints, through placement/routing.
Any future claim for changing that source must have its own functional and
routed evidence; positive slack in a different data cone does not justify
unrelated arithmetic changes.

## Tool and constraint boundaries

Both measured candidates use the same part/speed grade
`xc7a200tfbv484-1`, Vivado 2026.1 Linux build 6511674/IP 6504888, global
board XDC, six threads, and default synth/opt/place/phys_opt/route commands.
The experiment runner reuses project::create and build::synthesize, copies
the board build's implementation sequence through post-route reports, and
intentionally omits bitstream generation. It does not alter timing settings
or suppress checks to obtain a pass. Native verification uses Verilator
5.044, sbt 1.12.15 and Java 17.0.18. No formal equivalence, numerical
post-route simulation, or physical-board transaction was performed.

Constraint audit uses the full existing XDC without ignoring I/O paths.
No clocks or internal maximum-delay endpoints are missing. One 10 ns clock
and no clock-domain relationships/exceptions or bus-skew constraints are
present. Applicable setup/hold/pulse-width, route status, DRC, methodology,
CDC, clocks and exceptions reports are preserved in each board/analysis.
The baseline BASIC-license QoR-assessment limitation was not retried.

**The complete design is not fully constrained.** RESET/RX input-delay
coverage and TX output-delay coverage are absent. RX has two source-level
synchronizer flops and RESET has asynchronous assertion/two-flop release,
but the CDC report skips unclocked input ports; its safe summary cannot
establish those asynchronous interfaces are correctly constrained or
physically qualified. Their intended asynchronous exceptions, synchronizer
properties/placement and external requirements need separate justification.
The board CFGBVS/CONFIG_VOLTAGE warning remains unresolved, and pin/bank
voltage assumptions have not been validated against board documentation.
No arbitrary I/O delays, exception, voltage, or waiver was invented.
RAM output-pipeline and collision methodology warnings remain; functional
tests exercise the project's serialized memory ownership, not arbitrary
simultaneous read/write collisions. Internal setup closure is therefore
reported separately from complete interface/board signoff.

Official references used to validate report/register interpretation:
[2026.1 get_timing_paths](https://docs.amd.com/r/en-US/ug835-vivado-tcl-commands/get_timing_paths),
[2026.1 DSP register optimization](https://docs.amd.com/r/en-US/ug904-vivado-implementation/DSP-Register-Opt),
and [DSP48E1 register attributes](https://docs.amd.com/r/2025.1-English/ug953-vivado-7series-libraries/DSP48E1).
The actual mapped primitive properties and measured timing take precedence
over assumed register absorption.

## Candidate 2 routed result: rejected

The shift-based divider reduces its local worst-path levels from 16 to 12
and improves Softmax slack from +0.496 to +1.593 ns. Routed resources fall
from 2,433 to 2,408 LUTs, while FFs/BRAM/DSPs remain 1,688/179/19.
However, whole-design WNS regresses to −0.006 ns (TNS −0.006, one failing
endpoint): `stage_2/requant/integerReg_reg[1]/C` →
`handler/memoryA/ram_reg_0_13/DIADI[0]`, 9.643 ns data delay (3.640 ns
logic, 6.003 ns routing), 11 levels. WHS +0.054 and WPWS +4.500 ns pass.
The full design's routed setup loss defeats the local/resource gain.
The divider source was restored byte-for-byte. Its independent exact
regression is retained as coverage of the original algorithm; the hardware
rewrite is preserved only in experiment evidence.
No physical directive or timing constraint was changed to rescue this run.

The candidate's detailed response-register queries demonstrate the split
FC1 path after physical DSP optimization: weight BRAM → eight fabric input
FFs has +1.091 ns worst slack, while those FFs → DSP B has +3.301 ns.
These are candidate 2 measurements and are not mislabeled as candidate 1's
slack. The intervening FFs can move outside their original source hierarchy
(Vivado placed their rebuilt hierarchy under memoryA); their mapped nets,
DSP_REGISTER_OPT attributes and connectivity identify their function.

## Candidate 3: reduce the measured Linear drain cost

Use accepted candidate 1 with the original divider. The complete
pre-implementation cycle schedule (`vivado/build/closure_20261015/candidate3_linear_overlap/hypothesis.md`; historical path)
prepares outputIndex on the final response-capture clock, permits the next
input read on the previous output's acceptance edge, and goes directly to
response capture when both transfers occur. A stalled output still blocks
input acceptance and holds its data/metadata; bias changes only after the
old output is accepted. Sequential weightAddress already advances on the
response-capture clock, so both address forms remain aligned. There is no
additional register, arithmetic change, clock target change or DSP preference.

The measured model overhead is two clocks, one final drain per Linear,
rather than 138 clocks. All 38 focused tests pass, including exact protocol
models for simultaneous drain/refill, a continuous-transfer cycle bound,
parameter addresses, backpressure, reset and restart. All 16 nodes pass exact comparison: FC1 806,214 clocks (+1), FC2 2,714
(+1), all others unchanged. Complete ModelTop passes at 4,783,481 clocks
(+2, 0.0000418%), recovering 136 clocks relative to candidate 1. Routed
acceptance results are recorded below.

Candidate 3 also passes both saved-FPGA-RTL UART transactions at 11,675,405
clocks each (baseline +2), with final-input-to-first-output at 4,782,687
clocks (baseline +2). The same 868-clock bit period, ten output bytes,
final guard, bridge-fault assertion and restart-without-reset checks apply.
Simulation ModelTop RTL identities are saved separately from synthesis RTL.
Earlier candidates' transient model/node simulation directories were reused;
their source/configuration, exact logs and UART-tested FPGA RTL are preserved,
but the overwritten model/node RTL hashes are not retroactively asserted.

## Candidate 3 routed result and candidate 4 hypothesis

Overlap meets setup with WNS +0.046 ns, TNS 0, WHS +0.052 ns, THS 0,
and WPWS +4.500 ns. All 5,333 routable nets are routed without errors.
Routed resources are 2,454 LUTs, 1,688 FFs, 179 BRAM tiles and 19 DSPs.
The model/UART cost is only +2 clocks. However, this loses 0.044 ns WNS
and adds 21 LUTs versus accepted candidate 1, so it is not retained as
an improvement under the requested rule against worse routed timing.

The actual new worst is `stage_15/softmax/dividers_0/numeratorReg_reg[28]/C`
→ `result_reg[5]/D`, +0.046 ns: 9.909 ns data delay (3.643 ns logic,
6.266 ns routing), 17 levels. The next distinct memory cone is executor
`state_reg[1]/C` → `memoryA/ram_reg_0_17/ADDRBWRADDR[6]`, +0.232 ns;
FC1's worst is executor `state_reg[1]/C` →
`weightMem/data_reg_8_7/ENARDEN`, +0.385 ns. All remain clocked/constrained.
The same external I/O and board-voltage limitations persist.

Candidate 4 therefore combines candidate 3's exact overlap schedule with
candidate 2's exact fixed-shift divider, whose local cone reduction was
already demonstrated. It changes only the divider relative to candidate 3.
This combination directly targets the measured limiting cone while keeping
the +2-clock cost. Its hypothesis and acceptance boundary (`vivado/build/closure_20261015/candidate4_overlap_divider/hypothesis.md`; historical path)
require a full routed improvement over the +0.090 ns accepted candidate;
local Softmax gains alone do not establish acceptance. Candidate 2 remains
rejected as an independent configuration; its implementation is reused
only within this separately measured candidate.

Candidate 4 passes 51 focused tests, including all 8,699 exact divider cases,
all sixteen MNIST nodes and the complete model at 4,783,481 clocks. Only FC1
and FC2 add one clock apiece. Every saved parameter-protocol trace matches
candidate 3, including reset runs. The actual FPGA RTL passes both UART
transactions at 11,675,405 clocks and the same 4,782,687-clock compute
boundary. This verifies the combination without changing precision, vectors,
arithmetic expectations or stream watchdogs. Its simulation RTL snapshots
include the exact sixteen selected MNIST nodes, separately from FPGA RTL.

Source references for the mapped cones and changes:

| Responsibility | Source |
| --- | --- |
| Enabled one-cycle parameter read | [ParameterMemory.v](../../src/main/resources/ParameterMemory.v), [wrapper](../../src/main/scala/memory/ParameterMemory.scala) |
| Linear capture/commit/drain and row addressing | [Linear.scala](../../src/main/scala/operators/Linear.scala) |
| Original signed product/wrapping accumulator | [MAC.scala](../../src/main/scala/operators/common/MAC.scala) |
| Restoring division and final rounding | [DivideRoundEven.scala](../../src/main/scala/operators/common/DivideRoundEven.scala), [Softmax caller](../../src/main/scala/operators/Softmax.scala) |
| Shared address selection and sampled write address | [ModelExecutor.scala](../../src/main/scala/generator/ModelExecutor.scala), [MemoryHandler.scala](../../src/main/scala/generator/MemoryHandler.scala), [TensorMemory.scala](../../src/main/scala/memory/TensorMemory.scala) |
| Exact cycle/address/backpressure/reset oracle | [ParameterAddressSpec.scala](../../src/test/scala/operators/ParameterAddressSpec.scala) |

The experiment command list is in
commands.txt (`vivado/build/closure_20261015/commands.txt`; historical path); exact per-run
Vivado arguments are in each candidate's commands.sh. Full logs, XDC,
checkpoints, mapped primitive properties, resource/timing reports and source
snapshots remain separate. No training, extraction, parameter edits,
reference regeneration, broadened timing exception or relaxed target was used.

## Candidate 4 routed result and final decision

The combination meets setup at +0.047 ns WNS, TNS 0, 0/9,056 failing
setup endpoints; WHS +0.051 ns, THS 0, WPWS +4.500 ns. All 5,314 routable
nets are fully routed without errors. Resources are 2,409 LUTs, 1,688 FFs,
179 BRAM tiles, 19 DSPs. The measured model and UART cost remains +2 clocks.
Its current worst path is `sharedWindow/inputY_reg[0]/C` →
`handler/memoryA/ram_reg_0_15/ADDRBWRADDR[7]`: 9.084 ns data delay,
1.784 ns logic and 7.300 ns routing, seven levels. This explicitly shows
that removing the divider limit moves the limit back into shared address
selection rather than proving all control cones have ample margin.

Candidate 4 is not selected because its WNS remains 0.043 ns worse than
the accepted candidate 1. Candidate 1's Linear, original divider and
parameter/reset regression sources were restored byte-for-byte. Candidate
4's lower-cycle/lower-LUT result remains independently reproducible; no
expectation, clock target or constraint was changed to choose either result.

Post-route Explore was considered for candidate 4's route-dominated
address path. The matching [Vivado 2026.1 physical-optimization documentation](https://docs.amd.com/r/en-US/ug904-vivado-implementation/Physical-Optimization)
states timing-driven optimization exits when there is no negative slack.
That option was therefore not executed on this already-positive checkpoint;
no artificial negative slack or temporary clock/uncertainty change was
introduced. This is an unexecuted alternative, not a measured improvement.

The final source/RTL identities, candidate comparison, commands and all
report/checkpoint hashes are under
vivado/build/closure_20261015 (`vivado/build/closure_20261015`; historical path).
The retained route has +0.641 ns WNS improvement over the requested baseline,
removes all 27 setup failures and preserves exact integer behavior for the
exercised cases. Remaining signoff limitations are the unconstrained
asynchronous I/O treatment and unverified board properties described above.

## Final restored-source checks

The final FPGA elaboration succeeds and all five regenerated artifacts
(`FPGATop.sv`, FIRRTL, annotations, BlackBox resource list and ParameterMemory.v)
are **byte-for-byte identical** to candidate 1's measured FPGA artifacts;
see final-rtl-identity-check.json (`vivado/build/closure_20261015/final-rtl-identity-check.json`; historical path).
The final parameter/address/protocol/reset suite passes all 11 tests as one
run. The independent divider suite passes all four tests / 8,699 exact
quotients against the restored original divider. Its staged addition was
preserved without changing the index. References, parameters, vectors and
BlackBox resources still match all saved shared identities. Final source,
status, combined staged/unstaged diff and acceptance metrics are preserved.
No new routed claim is based on regenerated or different RTL.
