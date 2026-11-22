# Small ResNet P1 timing optimization experiments

C5 is accepted and applied to production: **100 MHz routed setup closes with
WNS +0.165 ns, TNS 0 and zero failing endpoints**, while inference remains
exactly **9,430,041 cycles**. Original and rejected evidence is preserved.
Target: `small_resnet_int8`,
P=1, `PIPELINING=0`, Mini `ShengtengMiniTop`, `xc7a200tfbv484-2`, 50→100 MHz,
Vivado 2026.1 build 6511674, two synthesis/implementation threads. Timing
constraints, operator protocols and the schedule are unchanged.

## Chronological history

| Experiment | Change | Routed WNS (ns) | Routed TNS (ns) | Failing endpoints | Inference cycle delta | Decision |
|---|---|---:|---:|---:|---:|---|
| Baseline | Original implementation | −5.603 | −247.464 | 205 | 0 | Reference |
| C1 | Add products `use_dsp=no` | −6.619 | −529.454 | 514 | 0 | Rejected; restored |
| C2 | Speculative physical scalar RAM read; preserve response qualification | −5.644 | −184.479 | 106 | 0 | Rejected: WNS regresses 0.041 ns |
| C3 | Reuse registered stage lifetime for scalar execution selection | −5.810 | −229.279 | 199 | 0 | Rejected: WNS regresses 0.207 ns |
| C4 | Exact INT8 unary product tables; original wider-input fallback | −2.030 | −59.406 | 48 | 0 | Accepted; superseded by C5 |
| C5 | Prove absence of ties; fold rounding bias into product lookup | +0.165 | 0.000 | 0 | 0 | Accepted; timing target met |

See the [baseline investigation](small-resnet-p1-timing-investigation.md) and
[C1 record](small-resnet-p1-add-experiment.md) for their evidence and identities.

## C2 diagnosis and candidate selection

The 159 baseline activation-memory endpoints are three distinct families:

| Family | Endpoints | Worst slack | Evidence |
|---|---:|---:|---|
| A/B/Skip read addresses | 155 | −1.344 ns | `path_033.rpt`, `path_038.rpt` |
| A/Skip write data | 2 | −0.324 ns | `path_134.rpt`, `path_164.rpt` |
| B write enable | 2 | −0.028 ns | `path_197.rpt` |

The reports are under `build/timing-investigation/small-resnet-p1-20261121/`.
The worst read-address path launches at `stageIndex_reg[1]`, traverses stage
decode, selected Requantize ready, handler pending/ready and admission, then
the enabled-read address-hold mux, ending at memory B `ADDRBWRADDR[0]`.
It has seven LUT levels, 1.429 ns logic and 9.419 ns routing delay. This is the
read port despite Vivado's `WRADDR` pin spelling. The write-data path instead
traverses the selected-stage output mux; it has six LUT levels and 8.950 ns
routing delay. Neither is a Conv address multiplier or a banking conflict.

Candidate options, each independently measurable:

1. Remove the physical enabled-read dependency in `TensorMemory`; retain
   accepted-request and enabled-lane response qualification. This removes the
   admission-dependent address hold without changing an observable cycle.
   Cost: physical reads also occur while idle, filling or stalled; power is
   not assumed unchanged. Invalid speculative data is never observable.
2. Replace P=1 priority stage-return selection with an explicitly one-hot
   reduction. This could shorten ready and write-data selection. Preserve
   execute/drain/default behavior and prove mutually exclusive selection;
   no registers or schedule changes are needed. Not combined with C2.
3. Predecode stage control on an existing scheduling edge if selection remains
   limiting. This may reduce index fanout but introduces redundant state and
   needs transition/reset evidence. Defer until measured local results justify it.

C2 selects option 1: one RAM-read expression and its explanatory comment.
`readEnabled`, `responseEnabled`, `dataValid`, zero padding, clear/release,
write accounting and handler saved-response/Skip handling remain identical.
An accepted enabled read still returns the same address one edge later. Reads
that overlap writes are speculative because an incomplete tensor cannot accept
a read; their undefined RAM data is masked. An accepted response still survives
a subsequent clear. The existing memory, handler, stall/restart and residual
tests exercise those contracts.

## Evidence location and validation

C2 uses `build/timing-investigation/small-resnet-p1-memory-c2/`, including an
independent `candidate/workspace`, baseline source snapshot, source identity,
commands, exit codes and logs. Original generated FPGA RTL/checkpoints and
trusted reference files are preserved. The previously documented derived
reference manifest is reused unchanged, SHA-256
`df3399c5d0d41f561964a07a8e04ba60566b0a64e5a104a5f28f72ffcf674b1a`.
The three known Add-node length-check failures are baseline harness failures;
they must be recorded separately from any candidate regression.

Compilation and FPGA elaboration pass (exit 0). The generated design retains
86 modules; after removing line comments and whitespace, **only `TensorMemory`
differs**. Its physical read enable is constant true. All clock, constraint and
Vivado flow sources are byte-identical to the original. Identities and the
module comparison are retained with the experiment.

| Functional check | C2 result |
|---|---|
| Memory/control/execution/residual | 55/55 passed across 16 suites, including five residual cases |
| ResNet complete saved model | 1/1 passed, identical expected outputs |
| ResNet inference cycles | 9,430,041; delta 0 |
| ResNet transaction cycles | 9,430,838; delta 0 |
| Expanded nodes | 26 passed; same three baseline Add length-check failures |
| Saved MNIST, P=1/2/4 | One vector passed at each P |
| Full operator suite | 101/101 passed across 15 suites |

The node failures remain `/Add`: 25088 versus 12544; `/Add_1`: 12544 versus
6272; `/Add_2`: 6272 versus 3136, all at `ModelReferenceTest.scala:34` before
elaboration. The combined model/node Make command exits 2 for those unchanged
baseline harness failures. No references or assertions were altered.

Saved MNIST inference/transaction cycles are respectively 4,701,000/4,701,797
at P=1, 2,346,866/2,347,271 at P=2 and 1,174,004/1,174,211 at P=4.
These are compatibility checks, not physical-support measurements or newly
established cycle-equivalence claims against a MNIST baseline.

## C2 final route and rejection

C2 is **rejected** under the explicit WNS rule. Final checkpoint inspection
reproduces WNS −5.644 ns (−0.041 ns relative to the original), TNS −184.479 ns
(+62.985 ns), 106 failing endpoints (−99). All failures are in
`clk_out1_nn2hl_clock_wizard`. The worst path is memory B
`ram_reg_0_6/CLKBWRCLK` → stage 7 Add `payload_data_0_reg[2]/D`, with
9.808 ns logic, 5.791 ns routing and 16 levels.

| Failing path family | Original | C2 |
|---|---:|---:|
| Residual Add | 32 | 32 |
| Activation read addresses | 155 | 3 |
| Activation write data | 2 | 1 |
| Activation write enables | 2 | 1 |
| Conv weight ROM → DSP | 14 | 15 |
| Conv traversal/control registers | 0 | 41 |
| Parameter ROM enables | 0 | 3 |
| Conv DSP reset/enable | 0 | 5 |
| Shared traversal control | 0 | 4 |
| Handler held-response control | 0 | 1 |

C2 removes the late admission hold cone from most read-address endpoints;
the remaining worst read address instead follows stage request selection and
has five LUT levels, 1.083 ns logic, 8.575 ns routing, −0.464 ns slack.
New failures include handler `held_reg` → Conv counter resets and enables;
the memory change does not remove ready/valid dependency elsewhere.
The global Add limit remains. Reduced TNS alone does not qualify acceptance.

Routed resources: 2,577 LUTs (−55), 1,976 FFs (−45), 59 DSPs (0),
50 RAMB36/16 RAMB18/58 BRAM tiles (all unchanged). All 8,054 routable nets
are fully routed, with zero errors. WHS/THS are +0.089/0 ns; pulse-width
slack/deficit +4.500/0 ns. No latches, missing internal clocks, unconstrained
internal endpoints or loops appear. Production constraints are unchanged;
existing asynchronous-I/O coverage limitations remain.

The build exits 2 after the completed route because the original Add DSP
tied-clock audit issue remains (`stage_11/add/primaryProduct/CLK`). Supplementary
read-only checkpoint reports provide complete routed timing, utilization,
DRC, methodology, CDC and endpoint evidence; no successful bitstream build or
clock-audit pass is claimed. Sources were never applied to production.
See `build/timing-investigation/small-resnet-p1-memory-c2/comparison.json`.

## C3: registered stage lifetime

C3 starts from the original implementation, including the original enabled RAM
read. During scalar `execute`, each stage's existing registered `control.busy`
already identifies the launched stage. Reuse it for `running` in place of a
fresh `stageIndex` decode. This targets the common stage-selection dependence
seen in both the original and C2 paths, without introducing registers or latency.
Start still decodes the scheduled index; completion still commits the final write.
An assertion checks busy/index equivalence throughout execution, in addition to
the existing at-most-one-busy-stage assertion. Launch, execute, completion, drain
and reset must maintain this invariant.

Evidence is isolated in `build/timing-investigation/small-resnet-p1-memory-c3/`.
The operator implementation is unchanged: reuse C2's 101 passing operator tests,
and rerun relevant Add/Requantize checks plus memory/control/residual integration
and saved-vector model/node verification.

C3 compilation/elaboration pass. Exactly `ModelExecutor` changes among the
86 generated modules. All 54 focused tests pass across ten suites, including
five residual, six Add and 26 Requantize cases. The ResNet saved model passes
with 9,430,041 inference and 9,430,838 transaction cycles (both deltas zero).
Nodes retain 26 passes and precisely the three original Add harness failures.
MNIST passes its saved vector at P=1/2/4 with the same cycle counts as C2.
The new busy/index assertion holds through these execution tests.

C3 is **rejected**. Final routed WNS −5.810 ns regresses 0.207 ns; TNS
−229.279 ns improves 18.185 ns; 199 endpoints are six fewer than the original.
The worst path remains Add: memory B `ram_reg_0_3/CLKBWRCLK` → stage 3 Add
`payload_data_0_reg[5]/D`, 10.083 ns logic + 5.273 ns routing, 18 levels
including two DSPs and eight carry blocks. Family counts are 32 Add, 91 RAM
read addresses, three RAM write data, 34 Conv core resets, 33 Conv traversal
controls, four Requantize resets, one Requantize arithmetic and one Conv weight
path. Reduced read-address failures do not improve the dominant global Add limit.

Resources are 2,644 LUTs (+12), 2,021 FFs (0), 59 DSPs (0), 50 RAMB36/16
RAMB18/58 BRAM tiles (0). All 8,178 routable nets are routed with zero errors.
WHS/THS: +0.071/0 ns; pulse width: +4.500/0 ns. No latches, internal clock
coverage gaps or loops appear. Constraints remain unchanged; the original Add
DSP clock-audit limitation remains. C3 was never applied to production.

## C4: exact unary INT8 product tables

Both memory/control trials retained the long Add cone and failed the required
global WNS improvement. C4 therefore targets that measured limit from the
original baseline, without retaining C2 or C3. It maps each INT8 operand's
centered, fixed-point product into an exact 256-entry combinational table,
following the existing Tanh lookup pattern. Tables retain the original product
widths. Wider operands retain the original multiplication. There is still one
widened sum, one round-to-even, the same activation/saturation and the same
output register and ready/valid behavior. This is an explicit bounded unary
lookup, unlike C1's generic multiplication mapping preference.

All 26 focused tests pass across seven suites, including nine Add cases and
five residual cases. Three Add cases exhaust all 65,536 operand pairs each
at F=2/32/52 with nonzero zero points, masks, last and stalls (196,608 pairs
total); original INT16/32 cases exercise the unchanged fallback. The saved
ResNet model passes at 9,430,041 inference/9,430,838 transaction cycles,
both deltas zero. Expanded nodes finish with 26 passes and the same three
baseline Add harness failures. Saved MNIST passes at P=1/2/4 with the same
cycles as earlier trials. C4 is accepted and applied to production, including
the exhaustive tests; production `sbt compile` passes.

The user completed the existing Vivado workflow during interruption. The agent
reused the routed checkpoint and exported separate read-only reports; synthesis
and implementation were not rerun. Source/RTL identity checks find exactly the
three specialized `QuantizedAdd` modules changed among 86 modules. Clock,
constraint, flow and build configuration sources match the original.

Final route: WNS −2.030 ns (+3.573), TNS −59.406 ns (+188.058), 48 failing
endpoints (−157), all in `clk_out1_nn2hl_clock_wizard`: 32 Add and 16 Conv
weight-to-DSP. No activation-memory/control endpoint fails in this route.
The worst path is Skip `ram_reg_0_4/CLKBWRCLK` → stage 11 Add
`product_i_9_psdsp/D` (an FDRE endpoint despite its name): 5.335 ns logic,
6.417 ns routing, 15 levels, with no DSP in the Add data path.

Routed resources: 3,461 LUTs (+829), 2,021 FFs (0), 47 DSPs (−12),
50 RAMB36/16 RAMB18/58 BRAM tiles (all 0). Reopened-checkpoint utilization
is 2.57% of available LUTs. All 8,398 routable nets are routed, zero errors.
WHS/THS +0.083/0 ns, pulse width +4.500/0 ns; zero latches, internal
unconstrained endpoints, missing clocks or loops. The normal clock audit
passes; the build still fails its legitimate setup-timing gate. Existing board
I/O coverage/CFGBVS warning limitations remain unchanged. No timing closure or
accepted bitstream is claimed. The user invocation's shell exit code was not
captured; its vendor log records the timing-gate failure.

Evidence: `build/timing-investigation/small-resnet-p1-add-c4/comparison.json`.

The original baseline checkpoint, reports, FPGA RTL/identity and build log are
additionally preserved under
`build/timing-investigation/small-resnet-p1-20261121/original-board/`, with hashes.
Future production builds can therefore regenerate without losing the reference.

## C5: fold exact rounding into a lookup when ties are impossible

C4's worst Add path still traverses sum, sticky/tie logic, a rounding-increment
carry chain and saturation. Runtime rounding can be removed for a domain proved
to contain no half-way sums. C5 derives both exact fixed-point coefficients
from the artifact and forms all 256 primary residues modulo 2^F. For each of
256 Skip values, it checks whether the complementary residue reaches 2^(F−1).
If no pair does, round-to-even equals `floor((p + q + 2^(F−1))/2^F)` over the
entire signed INT8 domain, including negative sums and nonzero zero points.

C5 precomputes the positive half-unit bias into the primary product table, with
enough signed width to retain every bit, and disables the runtime increment.
The widened sum and final shift still perform a single rounding; neither operand
is independently rounded. This removes rounding logic after the long sum path
without adding a register or changing ready/valid behavior. It is one conditional
arithmetic transformation, not a precision reduction. When any tie is possible,
or either operand is wider than INT8, the original rounding path remains.
No model names or measured coefficients are hardcoded.

The three current ResNet Adds have no ties, as independently enumerated in
C4's `candidate/remaining-add-analysis.json`. Tests cover both branches:
existing half-way cases and exhaustive F=2 retain tie handling; exhaustive
F=32/52 exercise folding, together with wider-input fallback and integration.
No timing improvement is claimed before routing.

C5 evidence is isolated in `build/timing-investigation/small-resnet-p1-add-c5/`.
The comparison baseline is accepted C4; original-baseline metrics are retained
separately. Fresh checks cover all nine Add tests, memory/control/residual
integration, the complete saved ResNet model and three Add node harness failures.
The 95 unchanged operator cases, 26 unchanged non-Add node checks and saved
MNIST P=1/2/4 checks are reused from their recorded passing runs; only Add RTL
changes, and MNIST instantiates no Add. RTL module identities must confirm this.

C5 compiles and elaborates. Only the three specialized Add modules differ from
C4's 86-module RTL. All 26 focused tests pass, including all 196,608 exhaustive
INT8 pairs, possible-tie cases and wider-input fallback. The saved model passes
at 9,430,041 inference and 9,430,838 transaction cycles (both deltas zero).
The three filtered Add node checks reproduce the exact baseline length failures;
no assertion or reference was changed. Implementation uses the same part,
clocks, constraints, directives and thread limits as C4.

## Final C5 acceptance

The full existing Vivado build exits **0**, including the normal timing gate,
clock/hierarchy audit and bitstream generation. Reopening its final routed
checkpoint reproduces the result. Bitstream, post-synthesis and post-route
SHA-256 values match the successful build receipt. C5 is applied to production;
production `sbt compile` also exits 0. Iteration stops because the requested
routed timing target is met.

| Final routed metric | C5 | Change from original |
|---|---:|---:|
| Setup WNS | +0.165 ns | +5.768 ns |
| Setup TNS | 0 ns | +247.464 ns |
| Failing setup endpoints | 0 | −205 |
| WHS / THS | +0.083 / 0 ns | No hold failures |
| Worst pulse-width slack / total deficit | +4.500 / 0 ns | Unchanged |
| Fully routed / routable nets | 8,202 / 8,202 | Zero routing errors |
| Inference / transaction cycles | 9,430,041 / 9,430,838 | 0 / 0 |

Every previously failing family now has zero failing endpoints: residual Add,
activation-memory/control, and Conv weight-to-DSP. The actual 100 MHz Vivado
path group `clk_out1_nn2hl_clock_wizard` has zero failures. The worst **passing**
setup path is `handler/memoryA/ram_reg_0_5/CLKBWRCLK` →
`stage_7/add/payload_data_0_reg[4]/D`, with +0.165 ns slack, 14 levels,
**4.589 ns logic + 4.793 ns routing = 9.382 ns data delay**.
Conv's final passing status is a measured whole-design routing result; its
operator and parameter-memory RTL were not changed.

| Routed resource | Original | C4 | Final C5 | C5 − original |
|---|---:|---:|---:|---:|
| LUT | 2,632 | 3,461 | 3,405 | +773 |
| FF | 2,021 | 2,021 | 2,021 | 0 |
| DSP48E1 | 59 | 47 | 47 | −12 |
| RAMB36 | 50 | 50 | 50 | 0 |
| RAMB18 | 16 | 16 | 16 | 0 |
| BRAM tiles | 58 | 58 | 58 | 0 |

C5 saves 56 LUTs versus C4; final LUT use is 2.53% of device capacity. The
overhead is reasonable for the measured timing improvement, with no additional
FF or BRAM cost. Synthesis counts (3,511 LUT / 1,938 FF / 47 DSP / 58 BRAM
tiles) are recorded separately and are not substituted for routed measurements.

Final checks find zero latches, missing internal clocks, unconstrained internal
endpoints, loops, hold failures or routing errors. Pulse width passes. There are
no added timing exceptions or constraint edits. No bus-skew constraint applies.
DRC has no errors; the existing CFGBVS and RAM/DSP mapping warnings remain.
Methodology retains the existing reset-LUT alert and RAM/multiplier/collision
warnings, with no large-setup-violation warning remaining.

The UART CDC-1 classification remains at the asynchronous pin/first sampler.
Checkpoint review confirms both UART synchronizer registers have `ASYNC_REG`
and occupy `SLICE_X46Y96`; the first register's only sequential endpoint is the
second register's D pin. Their **timed** interstage setup/hold slacks are
+9.038/+0.238 ns. Both reset synchronizer registers have `ASYNC_REG` and share
`SLICE_X36Y99`; release setup is +9.219 ns and worst reset distribution setup
is +2.427 ns. These reviews justify the unchanged intended asynchronous
boundaries; no CDC waiver was added. Existing board I/O coverage and CFGBVS
findings remain board-signoff limitations, distinct from the closed routed
setup/hold target. No physical-board numerical or cycle measurement is claimed.

## Final sources and evidence

- [QuantizedAdd.scala](../src/main/scala/operators/QuantizedAdd.scala): exact
  product lookup at line 18, artifact-derived tie proof at line 38 and conditional
  rounding at line 56. Possible ties and wider operands retain the original
  arithmetic; output storage, handshake, masks and last retain their boundaries.
- [QuantizedAddSpec.scala](../src/test/scala/operators/QuantizedAddSpec.scala):
  exhaustive cases at line 58. F=2 exercises possible ties, F=32/52 exercise bias
  folding; all 196,608 operand pairs pass with nonzero zero points and stalls.
- Exactly three specialized Add modules differ in the 86-module generated
  design. Rejected memory/control edits are absent from production.
- [C5 machine-readable comparison](../build/timing-investigation/small-resnet-p1-add-c5/comparison.json)
  records original/C4 deltas, all test reuse and failures, receipt/checkpoint/
  bitstream identities and final timing/resource/audit paths.
- [Successful build receipt](../build/timing-investigation/small-resnet-p1-add-c5/candidate/workspace/vivado/build/small_resnet_int8/p1/xc7a200tfbv484-2/ShengtengMiniTop/board/build-receipt.txt)
  identifies the exact accepted project and bitstream.
- [Final timing](../build/timing-investigation/small-resnet-p1-add-c5/candidate/analysis/final_timing.rpt),
  [utilization](../build/timing-investigation/small-resnet-p1-add-c5/candidate/analysis/final_utilization.rpt),
  [worst passing path](../build/timing-investigation/small-resnet-p1-add-c5/candidate/analysis/worst_setup_path.tsv)
  and [synchronizer structure](../build/timing-investigation/small-resnet-p1-add-c5/candidate/analysis/synchronizers/structure.txt)
  are read-only exports from the accepted checkpoint.
