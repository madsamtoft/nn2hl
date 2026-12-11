# Automatic pipelining V10: registered read-slot initialization

V10 makes one architectural change: selected activation fabrics initialize read
slots from their **registered requests**, one clock after reservation. This cuts
the measured traversal-address → range-check → `needed` dependency. All V9
memory, stage-control and Requantize output boundaries remain.

**Neither supplied build completed legal routing. There is no final routed
timing comparison or V10 timing-closure claim.** The selection below uses the
strongest available current path measurement, the V9 synthesis timing report.
It cannot establish that this is the worst path in a legal routed design.
No Vivado synthesis, placement, routing, physical optimization, bitstream
generation or programming is performed for V10.

## V8 and V9 evidence and comparability

The requested logs are:

- V8: `build/automatic-memory-pipelining-v8-local-20261109-140041/fpga/board/logs/build-20261109T130115-1753721.log`.
- V9: `vivado/build/mnist_int8/p32-dual-pipeline/xc7a200tfbv484-2/ShengtengMiniTop/board/logs/build-20261109T153715-2169430.log`.

The corresponding `reports/synth_timing.rpt`, synthesis/hierarchy utilization,
implementation `runme.log`, placed utilization, project settings, elaboration
identities and `ShengtengMiniTop_routed_error.dcp` archives were inspected.
Evidence and checks are under `build/automatic-pipelining-v10-20261109/`, notably
`timing-comparison.json` and `constraint-comparison.json`. Earlier interpretation
and boundary history remain in [memory pipelining](automatic-memory-pipelining.md),
[timing closure](automatic-memory-pipelining-timing-closure.md), and
[V9](automatic-pipelining-v9.md).

Every recorded elaboration source hash matches commit `6c55d04` for V8 and
`e848422` for V9. Both use the same saved MNIST model and parameter hashes,
P32, dual-port activation, four transaction slots, capacity 25,088, 8-bit
activation storage, quantized input, Requantize precision 32 and Softmax 24.
Both select the same six memory boundaries and one stage-control cycle; V9
additionally selects 128 local Requantize output registers across four stages.
The scalar-instance geometry is `[32,32,32,32,32,10,1]`.

Both runs use Vivado 2026.1 build 6511674, `ShengtengMiniTop`,
`xc7a200tfbv484-2`, a 20 ns input clock and PLL-generated 10 ns internal clock,
eight synthesis and implementation threads, and the existing default
`opt_design`, `place_design`, pre-route `phys_opt_design`, and `route_design`
commands. The saved requested settings differ only in RTL/build directories.
Board/clock/async constraint sources and build scripts match between revisions.
Checkpoint early, late and board constraints match after removing only
source-file provenance paths; main-XDC timing commands also match. The clock
IP constraints remain scoped to `clockGenerator/clock_ip/inst`, with async
exceptions applied late. No constraint or directive is changed here.

| Final implementation result | V8 | V9 |
| --- | ---: | ---: |
| Legal routing | Failed | Failed |
| Node overlaps | 12,503 | 16,940 |
| Unrouted / partially routed nets reported | 0 / 0 | 0 / 0 |
| Final routed WNS / TNS | Unavailable | Unavailable |
| Final routed WHS / THS | Unavailable | Unavailable |
| Final setup / hold failing endpoints | Unavailable | Unavailable |
| Final pulse-width slack / failing endpoints | Unavailable | Unavailable |
| Final worst setup / hold paths and routed utilization | Unavailable | Unavailable |

Zero unrouted nets does not mean legal routing: overlapping resources make both
attempts invalid. Both stop at `route_design failed` and retain an error DCP.
There are no final routed timing/path/utilization reports. Checkpoint ZIP headers
confirm tool/device/top; their embedded design-analysis JSON contains no tables.
Binary timing databases need Vivado to interpret. This host has no usable Vivado
executable; Docker access is denied and passwordless sudo is unavailable. No
implementation is launched to replace the missing reports.

The following numbers are **intermediate estimates only**, not final STA:

| Stage | V8 WNS / TNS (ns) | V9 WNS / TNS (ns) | Hold WHS / THS (ns) |
| --- | ---: | ---: | --- |
| Post physical optimization | −0.136 / −13.143 | −0.024 / −0.257 | Not reported |
| Router Phase 2.3 | −0.095 / −0.230 | +0.052 / 0 | V8 −0.250 / −2049.094; V9 −0.235 / −2161.840 |
| Later V9 router update | Not reported | −1.027 / −267.102 | N/A |

Those updates do not identify their endpoints. In particular, V9's temporary
positive setup estimate proves neither setup closure nor final hold failure.
Final reported global vertical/horizontal routing use is 49.1681% / 54.895%
for V8 and 43.1808% / 49.9311% for V9. Regional congestion and resource overlaps
still prevent routing; the global percentages do not measure routability.

## Available path and utilization measurements

These are **post-synthesis, unplaced estimates**, including estimated routing.

| Synthesis timing | V8 | V9 |
| --- | ---: | ---: |
| WNS / TNS (ns) | +0.973 / 0 | +0.844 / 0 |
| Setup failing / total endpoints | 0 / 155,853 | 0 / 158,497 |
| WHS / THS (ns) | +0.029 / 0 | +0.029 / 0 |
| Hold failing / total endpoints | 0 / 155,853 | 0 / 158,497 |
| Pulse width WPWS / TPWS (ns) | +3.870 / 0 | +3.870 / 0 |
| Pulse-width failing / total endpoints | 0 / 55,119 | 0 / 56,373 |
| Worst setup data delay (ns) | 8.817 | 8.946 |
| Setup logic / estimated routing (ns) | 3.553 / 5.264 | 3.662 / 5.284 |
| Setup logic levels | 11: 4 CARRY4, 7 LUT | 13: 6 CARRY4, 7 LUT |
| Largest listed setup data-net fanout | 32 | 32 |

Both worst setup paths start at
`design_/network/executor/banked/stage_2/stage/windows/loadChannel_reg[0]/C`.
V8 ends at `design_/network/executor/banked/fabric/needed_0_16_reg/D`;
V9 ends at `design_/network/executor/banked/fabric/needed_1_28_reg/D`.
The V9 path follows refill address arithmetic, the global stage read selection,
and incoming lane/range qualification into a dynamic transaction slot.
`BufferedConvControl` forms
`loadChannel * stride + row * width + column + lane`;
`BankedModelExecutor` selects that stage's request;
`BankedActivationMemory` previously computed `needed(readTail)` from the live
incoming address on the same edge that captured `requests(readTail)`.
This family persists across V9; the worst representative is 0.129 ns slower,
but changed endpoints/mapping and estimated routing preclude a same-path routed
regression claim. Clock fanout is excluded from the data-fanout figures.

Both synthesis worst hold paths are a direct FF → result-queue distributed-RAM
data input: 0.268 ns total, 0.141 ns logic / 0.127 ns estimated routing, zero
combinational levels and data fanout one. V8 launches at
`stage_6/stage/lane_0/softmax/outputDataReg_0_reg[0]/C` and ends at
`stage_6/stage/results_0/ram_data_reg_0_1_0_5/RAMA/I`. V9 launches at
`stage_0/stage/lane_0/requantizeOutputBits_data_0_reg[0]/C` and ends at
`stage_0/stage/results_0/ram_data_reg_0_1_0_5/RAMA/I`, under the same banked
executor prefix. V9 exposes a new short hold-path representative at its new
output boundary; its reported synthesis hold slack remains +0.029 ns. Final
hold-fixing consequences are unknown.

| Resource | V8 synthesis | V9 synthesis | V8 placed | V9 placed |
| --- | ---: | ---: | ---: | ---: |
| Slice LUTs | 112,142 | 111,948 | 107,969 | 107,865 |
| LUT as logic | 105,270 | 105,076 | 102,203 | 102,091 |
| LUT as memory | 6,872 | 6,872 | 5,766 | 5,774 |
| Registers | 43,853 | 45,107 | 44,205 | 45,709 |
| BRAM tiles | 197 | 197 | 197 | 197 |
| DSPs | 520 | 520 | 520 | 520 |

Placed counts precede physical optimization and routing. They are not routed
utilization. V9 adds 1,254 synthesis FFs and removes 194 synthesis LUTs; this
does not explain or eliminate the observed congestion by itself.

## Path-family classification and selected boundary

| Family | Evidence of V9's effect | V10 treatment |
| --- | --- | --- |
| Requantize rounding/saturation → addressed result queue | Direct dependency removed structurally in selected chains; split into arithmetic → output register and register → queue/fused tail. No matching detailed routed path exists to quantify delay improvement. | Preserve V9. |
| Fused tails / result-queue ready paths | Reverse elastic ready remains combinational; fused tails after the selected cut still exist. No report establishes a critical ready path. | Preserve. |
| FF → result queue hold | New V9 Requantize register appears as worst synthesis hold representative, replacing scalar Softmax; same synthesis hold slack. | Preserve; final hold analysis needed. |
| Traversal / global read selection → slot initialization | Worst synthesis setup family in both supplied builds; V9 does not cut it. | **One new registered initialization boundary.** |
| RAM return → response assembly / completion → response delivery | V8 return capture and FIFO delivery remain unchanged in V9 memory source. No detailed routed comparison establishes numerical improvement or elimination. | Preserve. |
| Read/write arbitration and physical write commit | Existing eligibility, command and completion cuts remain; congestion logs include these nets but are not timing-path reports. | Preserve. |
| Stage/reset and high-fanout metadata control | V8's registered stage control remains. Current setup representative has fanout 32, rather than evidence of a new global control bottleneck. | Preserve. |
| Conv cache/replay/MAC | No detailed current path report establishes this as the remaining worst family. | Preserve. |

V10 reuses the existing per-slot full-request register as the register boundary.
An accepted request reserves its FIFO slot immediately. A new per-slot
`readInitialized` flag starts false; on the following edge that slot initializes
`needed`, `arrived`, and padding/default `results` from its saved request.
Classification, candidate preparation and response delivery require initialized
state. Thus stale `arrived` bits cannot publish a recycled all-padding slot,
and stale `needed` bits cannot issue reads for the new occupant. Acceptance wins
over initialization if a slot is replaced on the same edge.

The path becomes:

```text
refill/traversal registers → address generation / stage mux → requests[slot]
requests[slot] → range check / lane state → needed, arrived, results
```

This divides an actual register-to-register dependency; it does not merely delay
a completion signal. Address, enable, lane-valid, padding and tag are captured
together. Slot ownership carries transaction identity and FIFO order through
initialization, classification, RAM issue, return assembly and consumption.
The source buffer cannot switch while read reservations remain. Physical write
commit and write-path circuitry are untouched.

Each slot initializes independently. Acceptance remains valid/ready with the
existing reserved capacity; full queues backpressure until consumption frees a
slot. This is an internal reserved pipeline stage rather than a bypass FIFO;
it cannot be overwritten while stalled. Reset/restart cancels reservations and
initialization validity. Existing response-stability, duplicate-return,
reservation, and physical-commit assertions remain, with added checks preventing
uninitialized candidate issue or response consumption.

## Automatic selection and metadata

For lanes L, transaction slots S, and capacity C, the deterministic footprint is
`L * S * ceil(log2(C))`. Select `read-initialization` only when:

1. Pipelining and the existing bank-eligibility boundary are selected.
2. C is not a power of two, so the address port requires a nontrivial range check.
3. The estimated replicated range-decode footprint exceeds 1,024 terms.

The score uses neither model names, layer names nor a requested-P equality.
P32 / four slots / C=25,088 scores 1,920 and selects the boundary in both
scalar- and dual-port fabrics. P16 / four slots scores 960 and keeps V9 hardware.
P16 / eight slots also scores 1,920 and selects it. Power-of-two capacities do
not select this range-check hypothesis. This budget is informed by available
measurements, not a physical slack predictor.

Metadata version is 10. It adds `estimated_read_initialization_terms` and the
ordered `read-initialization` memory boundary. P32 dual MNIST now has seven
memory boundaries, depth five, five additional RAM-backed read cycles and two
additional write cycles. Its prior classification, RAM-return groups (four),
stage-control launch cycle and `result_delivery` plan remain. All-padding
requests also gain one initialization cycle. Disabled plans select no boundary;
the additional state and stored initialization fields are not elaborated.
`scripts/fpga_identity.py` validates version, ordering, dependent boundaries,
score type and latency consistency while leaving selection in Scala.

The generated P32 dual sidecar contains this memory-plan excerpt:

```json
{
  "version": 10,
  "enabled": true,
  "lanes": 32,
  "banks": 16,
  "slots": 4,
  "capacity": 25088,
  "depth": 5,
  "stage_count": 7,
  "additional_read_latency": 5,
  "additional_write_latency": 2,
  "estimated_read_initialization_terms": 1920,
  "boundaries": [
    "read-initialization",
    "read-classification",
    "bank-eligibility",
    "write-eligibility",
    "write-command",
    "ram-response",
    "response-delivery"
  ],
  "ram_response_data_groups": 4,
  "read_classification_format": "port-lanes"
}
```

The added latency is one cycle per admitted request when uncongested, not one
cycle per scalar arithmetic output. Per-port conflict service still sustains
one physical command per clock, and requests can enter every clock with free
slots. Longer reservation lifetimes can lower effective throughput in a
four-slot fabric; saved-model measurements below quantify that cost.

The new validity state is S bits. Using registered request enables and padding
also keeps fields that previously could be optimized away: up to
`S * L * (1 + dataWidth)` bits, in addition to the already used address,
lane-valid and tag fields. Constants and unused lanes may reduce this cost.
No arithmetic, lane assignment, banking, port ownership, buffer ownership,
Conv cache architecture or public option changes. `PIPELINING=0|1` remains the
complete interface.
The emitted P32 dual RTL confirms 128 newly retained enable bits, 1,024 padding
bits and four initialization-valid bits: **1,156 additional declared register
bits** in these fields before Vivado optimization. Existing address, lane-valid
and tag registers are reused. This is an RTL storage count, not a synthesized
FF-utilization measurement.

## Software verification

All hardware-related software checks below pass. **The complete gate remains
incomplete because the unchanged Python cleanup test still exceeds its
30-second timeout.** Its investigation is recorded separately below.

| Check | Executed result |
| --- | --- |
| Production `sbt compile` | PASS, exit 0 |
| Focused pipeline selection/structure and new boundary | 8 tests PASS: five planner/structure cases, including 40 CHIRRTL elaborations; three new initialization tests |
| Broad memory/controller/generator/execution regression | 284 tests PASS across 11 suites, exit 0 |
| Sequential execution, separately selected | Five tests PASS in one suite, exit 0 |
| `make test-operators` | 95 tests PASS across 14 suites, including 27 Requantize cases, exit 0 |
| Strict saved MNIST references | Ten configurations PASS, one unchanged saved integer vector each |
| Isolated board Chisel elaboration | Nine configurations PASS, exit 0; no vendor build |
| Generated pipeline identity/metadata | All nine validate as version 10 |
| Full normalized RTL and initialization comparison | Seven configurations match V9 |
| Existing `python3 -B -m ci.run_python` suite | 208/209 PASS; one cleanup timeout, exit 1 |
| Independent unchanged cleanup test | Same timeout, exit 1 |
| Separate longer-budget cleanup diagnostic | Exact cleanup command and preservation checks PASS, exit 0; not an official test pass |

Counts are per command; overlapping cases are not summed as unique tests.
The broad command runs `memory.BankedActivationMemorySpec`,
`generator.BankedReadDispatcherSpec`, `model.ParallelExecutionSpec`,
`model.ParallelLinearSpec`, `model.ParallelConvSpec`, `generator.SchedulingPlanSpec`,
`generator.DirectMemoryReadSpec`, `operators.ParameterAddressSpec`,
`memory.TensorMemoryTest`, `controller.PoolAddressSpec`, and
`controller.ReadLayoutSpec`, with Verilator and verification enabled.
The final suite-count audit finds that the broad command used the nonexistent
`generator.SequentialExecutionSpec` selector: the actual package is `model`.
The original log is retained, and all five intended
`model.SequentialExecutionSpec` cases pass in a separate correctly selected run.
The reproducible runner is corrected; `verify-original.sh` preserves the
original command. Across these two regression commands, 289 cases execute in
12 distinct suites, with no failed, canceled, ignored or pending cases.

All 99 activation-memory cases pass. The three new cases explicitly enable the
boundary for P32 scalar, P32 dual, and P16 dual with eight slots. They repeatedly
recycle slots between inactive, all-padding, mixed, duplicate-broadcast and
conflicting requests, change the live input after acceptance, saturate response
reservations, and cancel before/after initialization with reset and restart.
Existing tests check physical commit accounting, one-cycle RAM return, per-port
throughput, oldest-slot priority, held responses, sparse masks and buffer
ownership. Both existing multiple-cut fused-chain tests and all four P32
stage-control/stall/repeated-model combinations pass.

| P | Dual port | Pipelining | Inference cycles | Transaction cycles |
| --- | --- | --- | ---: | ---: |
| 1 | false | 1 | 4,701,000 | 4,701,797 |
| 2 | false | 1 | 2,351,700 | 2,352,108 |
| 4 | false | 1 | 1,174,308 | 1,174,517 |
| 16 | false | 0 | 305,161 | 305,219 |
| 16 | false | 1 | 306,946 | 307,009 |
| 16 | true | 0 | 294,210 | 294,268 |
| 16 | true | 1 | 295,326 | 295,388 |
| 32 | true | 0 | 153,153 | 153,187 |
| 32 | true | 1 | 154,753 | 154,794 |
| 32 | false | 1 | 154,823 | 154,864 |

The first nine configurations have matching retained V9 measurements. Only
enabled P32 dual changes cycles; all eight banked configurations with a V9
baseline retain exact physical read/write counts. P1 has no banked-fabric
traffic counters. Both enabled P16 layouts and all three disabled saved-model
runs also match every stage/memory profiling counter. The extra enabled P32
scalar run establishes strict end-to-end output correctness for the other
selected layout; no retained V9 scalar-P32 cycle baseline is available. One
vector per configuration is sampled numerical evidence, not exhaustive proof
or a physical-support claim.

Normalized active board RTL and initialization hashes match V9 for disabled
P1 scalar, P4 scalar, P16 scalar, P16 dual and P32 dual, plus enabled P16 scalar
and P16 dual. Normalization removes only source-location comments and diagnostic
line numbers; assertion conditions/messages remain compared. Thus disabled
hardware structure and the measured disabled cycles are unchanged. Both selected
P32 layouts emit exactly four initialization-valid registers and retain all
128 V9 Requantize output registers. For every selected slot/lane, generated
`needed` initialization reads that slot's saved address, with no live
`io_read_bits` data RHS. All nonselected elaborations emit zero initialization
flags. Stage-control and result-delivery metadata match V9.

The integrity audit confirms 74 protected arithmetic, reference, model,
constraint, cleanup and build-script files and 40 prior timing-evidence files
unchanged. References are neither retrained nor regenerated. The initial
sandboxed sbt attempt fails before compilation on its read-only external boot
lock (exit 1); the installed-cache-access rerun passes. Python uses the existing
virtualenv plus already installed system PyYAML through `PYTHONPATH`; no
dependency is installed. No commit or push is performed.

Reproducible commands and detailed results are retained in `verify.sh`,
`verify-p32-scalar.sh`, `env.sh`, `scala-results.json`, `model-results.json`,
`python-results.json`, `rtl-equivalence.json`, `rtl-inspection.json`,
`initialization-register-bits.json` and `protected-integrity.json` under the
evidence root. The runner and additional scalar check execute software tests
and isolated Chisel elaboration only.

## V9 versus V10 inference cycles

These measurements use the same saved integer vector, strict manifests,
Requantize precision 32, Softmax 24, Verilator, and verification/profiling
enabled. They measure tensor execution rather than UART or board time.

| Configuration, pipelining enabled | V9 | V10 | Additional cycles | Change |
| --- | ---: | ---: | ---: | ---: |
| P32 dual | 154,438 | 154,753 | +315 | +0.203965% |
| P16 dual | 295,326 | 295,326 | 0 | 0% |
| P16 scalar | 306,946 | 306,946 | 0 | 0% |

P32 transaction cycles increase from 154,478 to 154,794 (+316). The additional
cycle beyond the inference delta is in final output gathering, outside the
frozen inference counter. P32 physical read/write counts match V9 exactly.

| P32 stage | V9 cycles | V10 cycles | Additional cycles |
| --- | ---: | ---: | ---: |
| Conv1 / fused tail | 12,594 | 12,596 | +2 |
| Pool1 | 1,779 | 1,975 | +196 |
| Conv2 / fused tail | 113,338 | 113,354 | +16 |
| Pool2 / Flatten / Requantize | 900 | 998 | +98 |
| Linear1 / fused tail | 25,116 | 25,117 | +1 |
| Linear2 / Requantize | 277 | 278 | +1 |
| Scalar Softmax | 427 | 428 | +1 |

The two pooling stages account for 294 of the 315 added inference cycles.
This is consistent with longer response reservations in a four-slot fabric;
the memory tests separately verify sustained per-port conflict service and
exact physical transaction counts. Extra latency is not attributed to numerical
computation or changed memory traffic.

## Existing Python timeout investigation

The pre-existing Python cleanup case
`test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion` independently
reproduces its 30-second timeout on eight literal `$(shell false)` overrides.
An independent minimal Makefile with only an `@true` recipe and eight such
command-line variables completes successfully in 46.508 seconds on this host's
GNU Make 4.4.1. This reproduces slow Make expansion without any project cleanup
code. The original test and timeout are unchanged; the required test remains
unresolved and the complete software gate cannot be described as all passing.
An additional diagnostic runs the exact cleanup command in the same disposable
fixture with a separate 180-second process budget: the slow override completes
in 93.403 seconds, exits zero, removes the intended generated artifact, and
passes all sentinel/tracked-file preservation checks. This is evidence of a
host Make-expansion timeout rather than a reproducible cleanup-function failure;
it does **not** turn the unchanged 30-second test into a pass. The diagnostic
command, stdout, durations and preservation outcome are retained in
`cleanup-diagnostic.json`.

## Timing expectation and manual validation

The expected benefit is to remove range qualification and distributed lane-state
initialization from the traversal/address-generation clock interval. It does
not split Conv address arithmetic itself, register reverse readiness, or solve
placement congestion. More retained payload registers and another local control
stage may increase area, clock load, routing pressure and hold-repair work.
No quantitative V10 delay, WNS, utilization or closure prediction is claimed.

The next manually run build must establish legal routing first, then final
setup/hold/pulse-width timing and constraint coverage. Both prior illegal routes
and the unresolved Python gate must remain visible when reviewing this candidate.
The command below is provided for manual use and **has not been executed**:

```bash
make fpga-build MODEL=mnist PARALLELISM=32 \
  DUALPORT=true PIPELINING=1 \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8
```
