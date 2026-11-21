# Automatic pipelining V11: local candidate-mask ownership

V11 makes one hardware change: in the automatically selected port-lane read
pipeline, each candidate's existing registered valid bit owns its exclusion
mask. Admission invalidates the candidate without clearing every mask bit.
This targets a measured 1,060-load admission net, adds **zero registers and
zero cycles**, and preserves exact duplicate membership and candidate refill.

**There is no V11 synthesis or routed result and no timing-closure claim.**
The V10 checkpoint was opened read-only; no synthesis, placement, routing,
physical optimization, bitstream generation or programming was run. The
largest newly identified failing family is model-reset distribution, including
Conv snapshot controls. This iteration does not change those structures.

## 1. Evidence and read-only method

This continues [V10](automatic-pipelining-v10.md), its
[build investigation](automatic-pipelining-v10-build-investigation.md), and
[memory pipeline contracts/history](automatic-memory-pipelining.md).
Evidence is in `build/automatic-pipelining-v11-20261110/`.

The inspected checkpoint is:

```text
vivado/build/mnist_int8/p32-dual-pipeline/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_routed_error.dcp
SHA256: 5b5fc391b084889b9081ca131fd4fb5e64fba88a14169be75e5824af00a3402e
```

Vivado 2026.1 build 6511674 from
`/mnt/games/Xilinx/2026.1/Vivado/bin/vivado` opened it using the existing
license. The design is `ShengtengMiniTop`, part `xc7a200tfbv484-2`, with the
existing 50→100 MHz PLL and constraints. Fresh reports confirm WNS −3.860 ns,
TNS −27,540.654 ns, 21,970 failing setup endpoints, WHS +0.047 ns and legal
routing. V10's setup failure remains the baseline.

[inspect_pipeline_locality.tcl](../vivado/scripts/inspect_pipeline_locality.tcl)
opens only the DCP and exports timing, routing legality, high-fanout loads,
endpoint locations and detailed paths. It refuses an existing output directory.
`checkpoint-reports-complete/` contains the successful complete run;
`net-locality.tcl` and `net-load-locations.tsv` record a separate read-only
inspection of 24 shared nets and request-address→`needed` paths. These scripts
do not open a project, launch runs, modify constraints or save a design.

The census uses `get_timing_paths -delay_type max -slack_lesser_than 0
-nworst 1 -max_paths 1000000`, then deduplicates endpoint pins. It obtains
**exactly 21,970**, matching the timing summary. Every pin is assigned to its
worst path's source/destination family. Different failing pins of one register
are distinct endpoints; this is not a count of unique FFs. Secondary paths
from other source families are not counted again. Endpoint coordinates and
individual slacks are in `failing-endpoints.tsv`; aggregates and sampled data
nets are in `physical-summary.json`.

Detailed reports contain at most 20 paths per family. Their delay percentages
and fanouts describe those paths, not all endpoints in the census. The original
ten-path report alone covered only ten endpoint pins. Initial launcher and
report-option failures are retained separately; the corrected complete
checkpoint run exited zero. AMD documents the
[timing-path query](https://docs.amd.com/r/2020.2-English/ug835-vivado-tcl-commands/get_timing_paths),
[timing report](https://docs.amd.com/r/2024.1-English/ug835-vivado-tcl-commands/report_timing),
and [high-fanout options](https://docs.amd.com/r/en-US/ug906-vivado-design-analysis/Report-High-Fanout-Nets-Options).

## 2. Full register-to-register endpoint census

Counts below are mutually exclusive worst-path attribution. Logic/routing
columns describe each family's worst representative, in ns. Fanout excludes
the clock tree. BRAM control-pin endpoints are included with FF endpoints.

| Startpoint → endpoint family | Failing endpoint pins | Worst slack | Logic / route | Largest data fanout in representative |
| --- | ---: | ---: | ---: | ---: |
| Saved request address → candidate mask D | 1,504 | −3.860 | 1.256 / 12.465 | 32 |
| Saved request address → read-port eligibility D | 40 | −3.828 | 0.769 / 12.879 | 16 |
| Admission/control → candidate mask R, excluding root-reset starts | 822 | −3.788 | 1.220 / 12.077 | 1,060 |
| Conv replay entry → operand/control | 196 | −3.742 | 0.589 / 13.000 | 89 |
| Conv replay entry → parameter memory | 46 | −3.723 | 0.609 / 12.482 | 89 |
| Model reset → distributed data/control pins | 12,481 | −3.593 | 0.799 / 12.811 | 778 |
| Other initialization/assembly → lane-state pins | 150 | −3.578 | 1.114 / 12.616 | 683 |
| Candidate mask/eligibility → candidate feedback | 437 | −3.460 | 1.398 / 11.950 | 17 |
| Registered stage active/running → consumers | 1,483 | −3.239 | 0.484 / 12.570 | 101 |
| Other source/endpoint pairs | 4,811 | −3.277 | 0.931 / 12.266 | 72 |
| **Total** | **21,970** | **−3.860** | | |

There are **1,037 failing candidate-mask R pins overall**: 822 in the admission
row plus 215 attributed to model reset. This overlapping endpoint-family count
must not be added to the exclusive table. The selected change removes the
source-level mask-clear dependency; it does not establish that 1,037 endpoints
will disappear from the next setup-failure report. Their data/enable paths can
still fail, and placement can change.

By coverage, model reset dominates: 12,481 pins, including 4,600 snapshot CE
and 4,598 snapshot R pins. By severity, request→mask and request→eligibility
are worst. Admission is nearly as severe and has a specific removable load.
Candidate feedback is already independently critical. The 4,811 other pins
remain explicit rather than being assigned to one of the ten originally
reported paths; their normalized endpoint/source groups are retained in the
evidence for follow-up.

The 4,811-row remainder is further classified by endpoint owner below. These
are disjoint subdivisions of the last row, not additional endpoints. Full
startpoint names and locations remain available for every pin.

| Endpoint owner within the remainder | Pins | Worst slack (ns) |
| --- | ---: | ---: |
| Saved request capture | 1,300 | −3.216 |
| Conv cache, operands and parameters | 985 | −3.277 |
| Read candidates and arbitration control | 846 | −3.207 |
| Write reservations and commands | 693 | −2.671 |
| Dispatcher queues and credits | 374 | −1.750 |
| Physical RAM command interface | 359 | −2.679 |
| Other stage arithmetic/result queues | 208 | −2.194 |
| Other fabric state/response delivery | 46 | −2.021 |

## 3. Routing, fanout and physical locality

### Request address → candidate broadcast mask

The worst path is `fabric/requests_2_address_9_reg[7]/C` →
`fabric/mask_58_15_reg/D`. Candidate 58 is physical port 14, slot 2. The source
is at `SLICE_X69Y57`, endpoint at `SLICE_X84Y51`, but the cone first travels to
`SLICE_X18Y27`, then `SLICE_X23Y30`, before returning through `SLICE_X82Y52`.
Nearby launch/capture FFs therefore do not imply a local dependency.

`p_1_in90_in[3]` has 32 sinks and consumes 6.516 ns on this path. The sink census
finds 16 candidate-mask LUT inputs and 16 selected-address LUT inputs. The
selected-address net `p_0_in195_in[3]` has 17 sinks: 16 mask-comparison LUT
inputs and one candidate-address D pin; its path segment takes 4.443 ns.
Together these two nets consume 10.959 ns. The complete path is 90.846% routing
with five logic levels. Across this family, failing destination slices span
X21–150/Y7–97. This is a distributed request/priority/equality network, not a
large arithmetic operator.

The current boundaries capture the request, initialization state, port-lane
eligibility, then complete candidate address/mask. The address mux and exact
selected-row comparison remain in one candidate interval; eligibility capture
does not capture local row data.

### Request address → read eligibility

`requests_1_address_4_reg[2]/C` at `SLICE_X115Y37` feeds
`readPortEligible_22_1_4_reg/D` at `SLICE_X115Y4`. Its first LUT is at
`SLICE_X51Y3`, followed by a LUT back at `SLICE_X115Y4`. The 16-load address
net takes 6.529 ns; the following one-load net takes 5.973 ns. Thus low fanout
alone does not establish locality. Routing is 94.365% of 13.648 ns through
only two LUTs. The 16 sinks are read-eligibility LUT inputs. Failing destination
slices in this family span X41–120/Y4–55.

### Admission, initialization and slot recycling

The worst admission path starts at stage-5 dispatcher metadata
`enq_ptr_value_reg[4]/C`, `SLICE_X35Y97`, and ends at
`fabric/mask_97_1_reg/R`, `SLICE_X50Y19`. Seven levels combine queue admission,
stage request selection and slot replacement. `fabric/replacing_1` is driven
from `SLICE_X83Y50`; its final segment takes 6.089 ns and has 1,060 loads:

| Actual sink group of `replacing_1` | Loads |
| --- | ---: |
| Candidate mask synchronous R pins | 503 |
| Saved request address CE pins | 480 |
| Saved request enable CE pins | 32 |
| Saved request lane-valid CE pins | 32 |
| Saved request padding CE pins | 2 |
| Combinational data/control inputs | 11 |

These are synchronous FDRE R pins, not an asynchronous board-reset path.
Other slots have the same 1,060-load structure; synthesis calls two of their
admission nets `requests_0_enable_0` and `requests_2_address_0[0]`. Their LUT4
drivers and sink census establish their function despite those names.
Admission-attributed failing mask-reset endpoints span X35–150/Y7–100.

V10's four `readInitialized` flags are not the new bottleneck: the worst
targeted flag path has **+1.250 ns** slack. A targeted saved-address→`needed`
query has worst slack **+1.313 ns** (0.694 ns logic, 7.934 ns routing). The
worst unrestricted `needed` path instead starts at `banked/state_reg[0]` and
fails at −3.578 ns with 12.616 ns routing. This distinguishes the successfully
cut address/range dependency from remaining control and cancellation gates.

### Conv replay and other distributed controls

Stage-2 `windows/replayEntry_reg` at `SLICE_X50Y38` drives an 89-load net.
The net census finds 81 cache selection LUT inputs plus replay/acceptance
controls. In the worst operand path it travels to `SLICE_X92Y57`, then through
an 86-load net to lane-18 `operands_endGroup_reg/D` at `SLICE_X126Y29`.
Those two nets take 5.896 and 7.104 ns. The parameter example continues to
`bias_9` BRAM `ENARDEN` at `RAMB18_X8Y3`, and has 95.348% routing delay.
Operand/control failing destination slices span X20–157/Y7–98. Slice and BRAM
coordinates use different grids and are not subtracted as physical distance.

Model reset starts at `SLICE_X75Y106`; its failing slice destinations span
X0–161/Y0–246. The worst snapshot CE path has four levels and 94.129% routing;
its cache reset net has 778 loads. Other global reset trees have 1,239 and
1,205 loads. Registered stage controls still fail across X20–161/Y27–233.
These findings explain why another address-data stage alone cannot establish
closure. V10 already uses 110,127 routed LUTs, with previously reported
level-5 east/west congestion. No register-count or fanout heuristic predicts
the resulting placement or routing.

Additional worst representatives make the remaining physical spans explicit:

| Register dependency | Source LOC | Destination LOC |
| --- | --- | --- |
| `state[0]` → `needed_1_6/D` | `SLICE_X77Y124` | `SLICE_X50Y49` |
| `mask_66_14` → `mask_66_11/D` | `SLICE_X70Y56` | `SLICE_X75Y55` |
| `stageRunning_6_rep__1` → `requests_2_address_20[3]/D` | `SLICE_X9Y79` | `SLICE_X119Y42` |
| Conv stage-2 `tap[4]_rep` → lane-12 `operands_endGroup/D` | `SLICE_X46Y24` | `SLICE_X147Y27` |

The nearby candidate-feedback FFs still have 11.950 ns routing delay; their
intervening selection/equality network must also be considered. The tap-driven
Conv representative, part of the remainder rather than replay-entry attribution,
has 0.931 ns logic / 12.266 ns routing and a largest sampled data fanout of 72.

High fanout alone is insufficient evidence: stage-2 `windows/responseEntry`
has 1,154 loads but worst reported slack **+1.796 ns**. It is not selected for
another register boundary in this iteration.

## 4. Alternatives evaluated and the one selected change

**Selected: reuse candidate-local registered validity for exclusion-mask
ownership.** This addresses the removable admission/reset loads while retaining
the existing pipeline boundaries. No other hardware hypothesis is implemented.

Port-local address/row copies could separate shared request wires from candidate
priority/comparison, but do not automatically become physically local. At this
geometry, a complete row copy per slot/physical port/eligible lane would add
`4 × 32 × 16 × 11 = 22,528` row bits before optimization, or 30,720 full-address
bits. Identical copies may merge, and their capture enables would add a large
new classification/initialization load. Smaller groupings need evidence of
consumer locality and a bounded capture-control design. They are not added here.

Splitting priority and broadcast membership into independently registered
suboperations would need to carry chosen row/address, eligible/remaining lanes,
slot/epoch ownership and valid state. A simple extra membership stage delays
successor preparation after consumption and cannot retain the existing one-read
per-port/per-cycle conflict service without additional lookahead/reservations.
Registering partial masks or combining masks from different candidate generations
is invalid. That larger protocol change is not part of this experiment.

Conv delivery could justify local elastic operand/control storage, but the
operand, first/endGroup/last, group/tap-derived parameter addresses and per-lane
acceptance must advance together. Registering only replay-valid or BRAM enable
would misalign data or responses. Its current issue/acceptance network is not
changed; neither are Conv arithmetic, snapshots or row-cache layout.

### Candidate ownership and exact semantics

Previously, port-lane candidates computed `eligible && !mask` and admission
cleared every mask bit. V11 computes:

```text
remaining_for_next_candidate = eligible && !(candidate_valid && current_mask)
```

The valid bit already belongs to this physical port and reserved slot. On
admission it is cleared with the existing replacement priority. The immutable
saved request and classification for the new slot occupant must be ready before
preparation. An unowned old mask therefore excludes no lanes. No transaction
generation is inferred from incoming request data or a live admission signal.

On first preparation valid is false, so all eligible lanes participate. On
consumption valid is true: the current exact mask is excluded while its
successor is prepared on the same edge. Actual issue also clears those lanes
from eligibility and `needed`. Lowest-lane priority, exact row equality,
duplicate broadcast, oldest-slot arbitration and consecutive conflict service
are unchanged. Stalled candidates retain address, mask and ownership.

Reset/restart cancels validity and reservations; unreset mask data has no owner.
Acceptance still wins on reuse. Tests cancel after preparation and during
conflicting service, then issue a new duplicate broadcast to catch stale-mask
exclusion. Existing ownership, nonempty-mask, duplicate-return, stable-response
and physical-write-commit assertions remain. Write issue/commit, two-buffer
barriers, banking, arithmetic and quantization are untouched.

## 5. Automatic selection and metadata

The public interface remains `PIPELINING=0|1`. Local ownership is selected
exactly for the existing port-lane candidate structure: enabled read eligibility,
selector score above 12, and `lanes × slots × banks² > 16384`. The selector score
uses bank/address decode, eligible requester priority and outstanding-slot
arbitration. Dual-port topology statically limits each physical port to one
lane half. There is no P32 equality, MNIST rule or new tuning option.

This is reuse of an already available local owner, not selection of another
pipeline stage. `MemoryPipelining` reports version 11. The ordered seven P32
dual-port memory boundaries and read/write added latencies 5/2 remain unchanged;
stage-control and Requantize plans also remain unchanged. New metadata records:

```json
{
  "candidate_mask_control": {
    "ownership": "local-valid",
    "local_groups": 128,
    "exclusion_lanes_per_group": 16,
    "reused_valid_bits": 128,
    "additional_register_bits": 0,
    "additional_latency": 0
  }
}
```

The 128 groups are `32 physical ports × 4 reserved slots`. Sixteen is the
number of statically eligible lane qualifiers per group, not a prediction of
total synthesized fanout. The existing local valid bit also feeds arbitration
and refill. Other enabled formats report `slot-prepared` with zero new local
groups; disabled fabrics report `none`. Identity validation checks the emitted
geometry, ownership, zero added storage and zero latency, without repeating the
Scala selection heuristic. No new state or logic is elaborated when disabled.

## 6. Physical benefit and risks

The expected benefit is removal of roughly 500 mask-reset loads from each
1,060-load admission net. Request capture still requires its 546 CE loads;
V11 does not eliminate admission distribution. Data masks remain the same width.
The direct queue-pointer→replacement-decode→mask-R dependency becomes admission
to the existing candidate-valid register, followed by valid-Q→local exclusion
logic→mask-D. Reusing that ownership boundary requires no extra transaction cycle.
It adds only candidate-local validity qualification to the exclusion network,
with at most the eligible lane count of new qualifiers per owner. It introduces
no new global initialization or control signal and no duplicated address array.

The emitted P32 dual-port board fabric confirms the structural change. These
are RTL counts, excluding simulation-only `_RAND_` variables, not mapped
Vivado resource counts:

| Fabric RTL structure | V10 | V11 |
| --- | ---: | ---: |
| Declared hardware register bits | 21,160 | 21,160 |
| Existing candidate-valid registers | 128 | 128 |
| Admission-driven mask-clear assignments | 2,048 | 0 |
| Local valid-and-mask qualifier expressions | 0 | 2,048 |

The cost is an extra local Boolean dependency before priority/membership. The
already failing candidate-feedback family can become worse, and a local signal
in source is not guaranteed to be placed locally. Synthesis can share gates or
change control sets. FF/LUT utilization, congestion, hold fixing and delay
changes require a new implementation. Neither fewer reset loads nor unchanged
register count proves better routed timing. The large model-reset and replay
families remain and are likely to limit overall closure even if this experiment
helps admission.

## 7. Software verification

Saved references were used throughout; no retraining or reference regeneration
was performed. Commands, complete logs, exit statuses and detailed result
audits are under the V11 evidence root.

| Check | Result |
| --- | --- |
| Production `sbt compile` | PASS, exit 0 |
| Planner/structure and focused memory protocols | 8 cases PASS: five planner/structure cases, including 40 CHIRRTL elaborations, plus three strengthened initialization/cancellation cases |
| Memory/controller/generator/execution regressions | 289 case successes across the 12 intended suites; interruption/resumption audited as described below |
| `make test-operators` | 95 cases PASS across 14 suites, exit 0 |
| Strict saved MNIST | Six configurations PASS, one preserved integer vector each, exit 0 |
| `.venv` Python suite | FAIL, exit 1: 201/203 cases pass; missing PyYAML import and unchanged cleanup timeout |
| Isolated board Chisel RTL emission | Nine configurations PASS, exit 0; no vendor implementation |
| Pipeline metadata and RTL connectivity | All nine version-11 plans validate; P32 scalar/dual local ownership matches emitted logic |
| Disabled RTL structural equivalence | P1/P4 scalar, P16 scalar/dual and P32 dual PASS against V10 |
| Unchanged enabled P16 RTL | Scalar and dual PASS against V10 |
| Final result/source/evidence audit | PASS, exit 0 |

The initial regression process was externally interrupted after 217 success
events. Four complete suites had already produced passing XML: activation
memory (99), dispatcher (10), parallel execution (37) and parallel Linear (34).
Its log also records the first 37 Conv successes. The original command has no
successful exit status and is not reported as a completed run.

The exact 26 remaining Conv test names were resumed and passed, exit 0. The
seven not-yet-run suites then passed all 46 cases, exit 0. The coverage audit
checks all 63 distinct Conv names, no duplicates between the two parts, and
`180 + 63 + 46 = 289`. The initial log and four suite reports are preserved in
`regression-interrupted.log` and `regression-before-interruption/`.
`verify.sh` records the original full command; `resume-verification.sh` records
the commands actually used to finish. Counts overlap between focused,
regression and operator commands and are not summed as unique tests.

The regression set includes `memory.BankedActivationMemorySpec`,
`generator.BankedReadDispatcherSpec`, parallel execution/Linear/Conv,
`model.SequentialExecutionSpec`, execution planning, direct reads, parameter
addressing, tensor memory, pool addressing and read layouts. It covers multiple
slots, duplicates, conflicting rows, ordered delivery, backpressure, reset,
restart and actual write-commit barriers. Cancellation coverage now includes
post-preparation and partially serviced candidates carrying nonzero mask data.
The P32 dual-port emission confirms no admission clears and the existing 128
local owners. P32 scalar similarly replaces 4,096 clears with local qualifiers
and retains 26,280 declared fabric register bits. Every emitted banked fabric
retains its V10 declared register-bit count.

The seven equivalence configurations compare **all active RTL files and RAM
initialization data**, not just a selection of signals. Only source-location
comments and line numbers in assertion diagnostics are normalized. Hardware
statements, widths, constants and initialization data are unchanged. This is
generated structural equivalence, not a formal proof over every geometry.
The nine plans differ from V10 only in the version and new candidate-mask
control metadata; selected transaction boundaries, stage/result plans and
latencies remain unchanged.

`scala-results.json`, `model-results.json`, `rtl-equivalence.json`,
`rtl-inspection.json`, `protected-integrity.json` and `final-audit.log` contain
the final audit results. All 74 V10-protected files still match, including the
saved model/parameter/vector files, operators, constraints and cleanup/build
sources. The checkpoint digest also remains unchanged. The complete software
gate is nevertheless **incomplete** because of the Python failures below.

## 8. V10 versus V11 inference cycles

All six newly executed strict-reference configurations match V10 outputs,
inference/transaction cycles, every stage's cycles/stalls/conflicts, and all
memory traffic-counter records exactly.

| Configuration | V10 inference cycles | V11 inference cycles | Overhead | Stage physical reads in both | Stage physical writes in both |
| --- | ---: | ---: | ---: | ---: | ---: |
| P32 dual | 154,753 | 154,753 | 0 (0.000%) | 69,934 | 47,188 |
| P16 dual | 295,326 | 295,326 | 0 (0.000%) | 95,150 | 47,188 |
| P16 scalar | 306,946 | 306,946 | 0 (0.000%) | 69,934 | 47,188 |

These are sums of the seven execution-stage physical command counters. Each
also has 784 initial loading writes, unchanged, for 47,972 writes including
loading; output draining is outside these stage totals. The corresponding V11
transaction cycles are 154,794, 295,388 and 307,009, also unchanged.

The scalar P1/P2/P4 regression configurations pass at respectively 4,701,000,
2,351,700 and 1,174,308 inference cycles, identical to V10. The P1 stage traffic
counters are not instrumented. Measurements are tensor-level simulation, not
UART or physical-board execution. One saved vector per configuration does not
establish exhaustive numerical equivalence or physical timing support.

## 9. Separate Python cleanup investigation

The unchanged official test
`test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion` was rerun
independently: one test, exit 1, the same 30-second timeout. The failing command
uses eight literal `$(shell false)` Make overrides. It runs only in a disposable
test repository, never against this checkout's artifacts.

A fresh minimal Makefile containing only `all: @true` reproduces the problem:
four overrides take 0.030 s, six take 0.789 s, and eight exceed 30 seconds.
Adding `unexport` for those variables to the **disposable diagnostic Makefile**
makes the eight-override case complete in 0.0023 s. This isolates recursive
shell-variable/environment expansion in GNU Make 4.4.1 from project cleanup.
`cleanup-minimal-current.json` records the experiment. Production Makefiles,
cleanup code, the test and its timeout are unchanged. This diagnostic does not
turn the official timeout into a passing test.

The system-Python suite invocation failed on missing packages. The rerun after
activating the existing `.venv` ran 203 cases: 201 passed, one `test_ci` import
failed because PyYAML is absent, and cleanup timed out. Exit status is 1. No
dependencies were installed. The PyYAML gap is also documented in
[Python environment requirements](requirements.md#python-environment).
The complete Python gate is **not passing**.

## 10. Exact next manual FPGA build

Run from the repository root after reviewing the software results. This command
was **not executed**. It elaborates the current V11 source and uses entirely new
RTL and Vivado project directories, preserving the V10 routed failure:

```bash
source .venv/bin/activate
source /mnt/games/Xilinx/2026.1/Vivado/settings64.sh
export XILINXD_LICENSE_FILE=/home/mads/.Xilinx/Xilinx.lic
export PATH="/home/mads/.sdkman/candidates/sbt/current/bin:$PATH"
v11_manual_root="build/automatic-pipelining-v11-manual-$(date -u +%Y%m%dT%H%M%S)-$$"
make fpga-build MODEL=mnist PARALLELISM=32 DUALPORT=true PIPELINING=1 \
  FPGA_RUNTIME=native \
  FPGA_VIVADO_LINUX=/mnt/games/Xilinx/2026.1/Vivado/bin/vivado \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8 \
  FPGA_RTL_DIR="$v11_manual_root/rtl" \
  FPGA_BUILD_ROOT="$v11_manual_root/fpga"
```

Keep timing acceptance enabled. Compare admission-net sink counts and candidate
feedback as well as final WNS/TNS, endpoint-family coverage, legal routing,
hold/pulse width, resource/control-set pressure and regional congestion.
Constraint/DRC/CDC review remains required for a physical support claim. No
commit or push is performed in this iteration.
