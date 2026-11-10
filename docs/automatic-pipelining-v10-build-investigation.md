# Automatic pipelining V10: failed-build investigation

Investigated 2026-11-10. **The latest build completed legal routing and failed
post-route setup-timing acceptance.** This differs from the preceding V8/V9
attempts, which failed routing legalization. V10's initialization boundary is
present and interrupts its intended dependency. The evidence does not establish
a V10 pipeline defect or justify another registered boundary. **No production
source correction was made.** P32 dual remains unsupported by accepted physical
timing evidence.

No Vivado process, synthesis, placement, physical optimization, routing,
bitstream generation, programming, reference generation, commit or push was
performed during this investigation. Existing working-tree V10 changes remain.

## 1. First meaningful failure and stage

The primary log is
`vivado/build/mnist_int8/p32-dual-pipeline/xc7a200tfbv484-2/ShengtengMiniTop/board/logs/build-20261109T221254-2970083.log`.
Below, `BOARD` denotes its enclosing `board/` directory. Corresponding workers
are `BOARD/project/nn_mnist_int8.runs/{synth_1,impl_1}/runme.log`.

| Stage | Evidence / result |
| --- | --- |
| Elaboration, synthesis and resource mapping | Completed; synthesis reports 0 errors, 0 critical warnings, 1,032 warnings. No inferred latches. |
| Placement and pre-route physical optimization | Completed. Post-place estimated WNS −0.006 ns; post-physopt estimated WNS +0.018 ns, TNS 0. |
| Routing and legalization | Completed successfully. Final router status: 0 failed, unrouted or partially routed nets; 0 node overlaps. Route-status report: all 178,256 routable nets fully routed, 0 routing errors. |
| Final setup | **FAIL:** WNS −3.860 ns, TNS −27,540.654 ns; 21,970 / 160,689 endpoints fail. |
| Final hold | PASS: WHS +0.047 ns, THS 0; 0 / 160,689 endpoints fail. |
| Final pulse width | PASS: WPWS +3.870 ns, TPWS 0; 0 / 57,173 endpoints fail. |
| Report export | Completed, including timing, utilization, clocks, exceptions, CDC, methodology and DRC. |
| Build acceptance | **FAIL:** the post-route hook rejects negative setup slack. No accepted bitstream/receipt results. |

The first causal router warning is `[Route 35-447]` at primary-log line 12993:
“Congestion is preventing the router from routing all nets.” The following
sentence says the router will prioritize routing completion over timing
optimization. This warning describes the routing difficulty; it is not a final
legality failure. Lines 13136–13143 show zero final failures/overlaps, line 13192
reports successful route verification, and lines 13221–13230 report successful
router/`route_design` completion.

The first final timing failure diagnostic is line 13248:

```text
CRITICAL WARNING: [Timing 38-282] The design failed to meet the timing requirements.
```

The first fatal condition is line 13298:

```text
Timing failed. See reports/route_timing.rpt.
```

`run_hook::route_post` in `vivado/scripts/run_hook.tcl` exports reports and DRC,
then calls `build::accept_timing`. That procedure in `vivado/scripts/build.tcl`
checks negative max/min slack and raises this error with `FAIL_TIMING=1`.
The subsequent hook-source failure, `[Vivado 12-13638] Failed runs(s): 'impl_1'`
and `[Common 17-39] 'wait_on_runs' failed` are consequences. The
`.route_design.error.rst` marker and `ShengtengMiniTop_routed_error.dcp` name
therefore do **not** establish illegal routing: this run failed in its
post-route hook after routing succeeded. The ordinary `post_route.dcp` write
comes after acceptance and was not reached.

This is an implemented hardware **setup-timing failure**, not an RTL syntax,
mapping, capacity, license, report-I/O, tool-crash or host-memory failure.
The worker exits normally after saving its error checkpoint. Its last recorded
peak memory is about 4,966 MB with about 9 GB free physical memory; no kill/OOM
or abnormal termination is recorded. These process figures are not aggregate
host-memory measurements.

Final values above come from `BOARD/reports/route_timing.rpt`, dated
`Tue Nov 10 03:39:30 2026` by Vivado. The router's −3.861 ns / −27,590.826 ns
setup estimate and +0.044 ns hold estimate are intermediate values, distinct
from final STA. Earlier positive setup estimates did not establish closure.

## 2. Root-cause path and congestion evidence

The final worst setup path in `reports/route_timing.rpt:261` is:

```text
design_/network/executor/banked/fabric/
  requests_2_address_9_reg[7]/C → mask_58_15_reg/D
```

It has a 10 ns requirement, 13.721 ns data delay, **1.256 ns logic and
12.465 ns routed delay (90.846%)**, five logic levels
(`CARRY4=1 LUT3=1 LUT4=1 LUT6=2`), −0.117 ns clock skew and 0.094 ns uncertainty.
Two data nets alone consume 10.959 ns:

| Net | Fanout | Delay | Physical span shown in path |
| --- | ---: | ---: | --- |
| `p_1_in90_in[3]` | 32 | 6.516 ns | launch FF `SLICE_X69Y57` → LUT `SLICE_X18Y27` |
| `p_0_in195_in[3]` | 17 | 4.443 ns | LUT `SLICE_X23Y30` → LUT `SLICE_X82Y52` |

Source mapping: `BankedActivationMemory.scala:220–247` forms eligible lanes,
one-hot lane priority, `nextAddress`, then compares each lane row against the
selected address to form `nextMask`. The registered candidate mask holds
duplicate/broadcast membership. Generated candidate index 58 is physical
port 14 / reservation slot 2. This is the existing candidate-selection and
row-comparison cone, downstream of request capture, initialization and
port-eligibility classification. Its address payload still comes from the
immutable request registers; registering eligibility did not register local
copies of every address bit.

The worker's `ShengtengMiniTop_timing_summary_routed.rpt` contains ten setup
paths, revealing more than one failing family. Names below omit the common
`design_/network/executor/banked/` prefix.

| Representative family | Slack | Logic / route delay | Largest listed data fanout |
| --- | ---: | ---: | ---: |
| `fabric/requests_2_address_9[7]` → `fabric/mask_58_15/D` | −3.860 ns | 1.256 / 12.465 ns | 32 |
| `fabric/requests_1_address_4[2]` → `fabric/readPortEligible_22_1_4/D` | −3.828 ns | 0.769 / 12.879 ns | 16 |
| stage-5 dispatcher metadata enqueue pointer → `fabric/mask_97_1/R` | −3.788 ns | 1.220 / 12.077 ns | 1,060 |
| stage-2 `windows/replayEntry` → lane-18 Conv `operands_endGroup/D` | −3.742 ns | 0.589 / 13.000 ns | 89 |
| stage-2 `windows/replayEntry` → bias-9 BRAM `ENARDEN` | −3.723 ns | 0.609 / 12.482 ns | 89 |

Other entries repeat mask, admission/reset and Conv replay/BRAM-enable families.
The pointer-to-mask reset path maps to read admission/slot replacement;
`mask` is cleared on `io.read.fire` for a recycled slot. It is distinct from the
four new `readInitialized` flags. All ten paths have approximately 90–96%
routed delay. The failure cannot be explained as one deep arithmetic chain.

The router reports regional congestion with effective levels 4 north/south
and 5 east/west, despite final global vertical/horizontal routing use of only
41.53% / 48.1113%. Placed logic uses 110,127 LUTs (82.31% of the available
post-prohibition count). Routing starts with estimated WNS +0.153 ns, then
reports the congestion warning; during rip-up/reroute it reaches −5.656 ns
before recovering to the final result. This directly supports
**congestion-driven routing delay and distributed control/data connectivity**
as the timing mechanism. Exact attribution of individual route detours to
new V10 load would require further physical inspection or a controlled
comparison; the log alone cannot establish it.

Hold repair completed. The router identifies nine pins with tight setup/hold
constraints versus 101 in V9. Phase-2.3 hold estimates are V10
−0.252 / −2,025.641 ns WHS/THS versus V9 −0.235 / −2,161.840 ns. These mixed
intermediate indicators do not show a general increase in hold-fixing demand.
No comparable final V9 hold report or quantitative hold-repair detour/cell
count survives in the inspected evidence. The referenced full
`tight_setup_hold_pins.txt` is absent from the inspected worker directory;
the top-five lists survive in both logs. No evidence establishes a new
V10 initialization short-path failure. Final worst hold is an existing
stage-4 position-register → result-queue distributed-RAM input path, with
zero combinational levels, 0.207 ns data delay and +0.047 ns slack.

## 3. V9/V10 identities and valid comparisons

Current project settings, RTL identity, RTL hashes and elaboration source hashes
were checked. All recorded production sources match both the current workspace
and the previously software-verified V10 source identity. The complete board
identity, including RTL hashes and pipeline plan, also equals that verified V10
board identity. Relative to the V9
source identity, only `MemoryPipelining.scala` and `BankedActivationMemory.scala`
change. Model hash, all parameter hashes, precision, quantized input, top,
P32/dual-port geometry, clocks and baud match V9.

Both use Vivado 2026.1 build 6511674, `xc7a200tfbv484-2`, Mini 50→100 MHz PLL,
8/8/8 threads, default opt/place/pre-route physopt/route commands and identical
saved requested settings. Build/constraint sources match V9. Error-checkpoint
early/late/board XDC match the retained V9 canonical hashes after removing only
source-file provenance; main-XDC timing commands also match. No constraints,
clock/reset behavior, pins, implementation directives or recovery steps changed.

V9's ordinary project/RTL/report paths were reused by the user's V10 build.
The V9 primary log remains, but those current paths now contain V10 data.
V9 numbers below come from the **pre-existing frozen**
`build/automatic-pipelining-v10-20261109/timing-comparison.json`, corroborated
where possible by its original log. They are not reread as V9 from overwritten
report paths. This investigation does not rerun the old comparison scripts,
which would mislabel current V10 data as V9.

| Measurement | V9 | V10 |
| --- | ---: | ---: |
| Synthesis WNS / TNS | +0.844 / 0 ns | +1.793 / 0 ns |
| Synthesis WHS / THS | +0.029 / 0 ns | +0.029 / 0 ns |
| Synthesis WPWS / TPWS | +3.870 / 0 ns | +3.870 / 0 ns |
| Synthesis worst setup delay; logic levels | 8.946 ns; 13 | 7.997 ns; 14 |
| Post-physopt WNS / TNS, estimated | −0.024 / −0.257 ns | +0.018 / 0 ns |
| Final legal routing | No: 16,940 overlaps | Yes: 0 overlaps/errors |
| Final setup WNS / TNS | Unavailable | −3.860 / −27,540.654 ns |
| Final hold WHS / THS | Unavailable | +0.047 / 0 ns |

The prior V8 stage-control build
`build/automatic-memory-pipelining-v8-local-20261109-140041/fpga/board/logs/build-20261109T130115-1753721.log`
also failed legalization, with 12,503 overlaps. Its synthesis WNS was +0.973 ns.
The earlier **V8 RAM-capture-only** candidate legally routed at −1.538 ns WNS;
that is a different architecture from the V8 stage-control/V9/V10 sequence.
See [V8 evidence](automatic-memory-pipelining-v8.md),
[V9](automatic-pipelining-v9.md), [V10](automatic-pipelining-v10.md) and
[boundary history](automatic-memory-pipelining.md). Neither illegal V8 nor
illegal V9 intermediate WNS is a valid final-STA baseline for V10. A routed
V9→V10 timing regression magnitude cannot be calculated.

| Resource | V9 synthesis | V10 synthesis | V9 placed | V10 placed | V10 routed |
| --- | ---: | ---: | ---: | ---: | ---: |
| Slice LUTs | 111,948 | 114,331 | 107,865 | 110,127 | 110,127 |
| LUT as logic | 105,076 | 107,459 | 102,091 | 104,357 | 104,357 |
| LUT as memory | 6,872 | 6,872 | 5,774 | 5,770 | 5,770 |
| FFs | 45,107 | 45,372 | 45,709 | 45,907 | 45,907 |
| BRAM tiles | 197 | 197 | 197 | 197 | 197 |
| DSPs | 520 | 520 | 520 | 520 | 520 |

V10 adds 2,383 synthesis logic LUTs and 265 FFs; placed deltas are +2,262 LUTs
and +198 FFs. This is a real area/routing-pressure cost, not proof of its
causal contribution to a failed route or timing regression. Synthesis and
routed utilization show zero latches. BRAM mapping remains 96 RAMB36E1 plus
202 RAMB18E1; distributed memory and DSP totals show no mapping collapse or
unsupported structure. The activation fabric accounts for 78,449 synthesized
LUTs / 18,656 FFs, with 32 RAMB18s and no DSPs. Placed control sets total 3,169;
methodology flags control-set pressure. A matched V9 control-set analysis is
not available here.

## 4. Did V10 cause this failure; is a correction justified?

V10 reuses saved request registers and adds four initialization-valid bits.
It retains request enables and padding that were previously removable: 1,156
additional declared RTL bits before optimization, as recorded in the original
V10 inspection. This raw storage count is not the synthesized FF delta.
The plan/score/metadata calculation executes during elaboration; JSON metadata
does not become a runtime decode network.

Fresh inspection of the exact board RTL checks all 128 `needed` initialization
assignments: each uses its slot's saved request address, with no incoming
`io_read_bits` bypass. Four `readInitialized` register declarations exist.
Initialization gates classification, preparation and response availability;
acceptance overrides initialization on slot replacement. Reset/restart and
reservation/commit behavior retain their tested implementation.

The original V9 worst synthesis path was
`stage_2/stage/windows/loadChannel_reg[0]/C → fabric/needed_1_28_reg/D`.
V10 splits it at `requests[slot]`. V10's worst synthesis path is instead
`banked/state_reg[0]/C → fabric/unissued_3_11_reg/D` (7.997 ns data delay).
The physical worst path is request address → duplicate mask, an existing
candidate cone whose source body is unchanged by V10. Thus the intended cut
is structurally real, and the worst reported synthesis family moved. This
does not quantify the original family's routed slack or prove every
initialization path meets timing; targeted checkpoint paths are still needed.

**Decision: retain V10 unchanged; implement zero pipeline corrections.**
There is no demonstrated missing cut, bypass, new latch/RAM inference fault,
initialization ordering fault or new failing short path. V10 changes load and
physical mapping and may contribute indirectly to congestion; it cannot be
exonerated from all physical effects. But congestion predates it, V10 now
routes legally, and the final bad paths span existing unrelated cones.
No available report identifies a new `readInitialized` fanout bottleneck.
The reported 1,060-load admission/reset cone merits inspection independently.

Another register stage is **not justified by this evidence alone**. The worst
candidate path already has only five logic levels and very long wires; other
bad families have only two levels. Additional distributed registers could
increase clock/control load, congestion and hold work without correcting those
routes. A future candidate must demonstrate how it reduces the measured
connectivity/physical span and preserves successor preparation, duplicate
reads, reservation identity and throughput. No new public option, hardcoded
P/model selection, clock/constraint change or post-route recovery is proposed.
`PIPELINING=0` and existing automatic `PIPELINING=1` selection remain unchanged.

## 5. Software verification and execution cycles

No production/test source changed in this investigation, so compilation and
simulation were **not rerun**. The following are retained V10 results, checked
against their saved summaries/logs and the matching production source identity;
they are not newly executed tests.

| Existing V10 check | Recorded result |
| --- | --- |
| Production Scala compilation, in the regression command | PASS, exit 0 |
| Focused pipeline/initialization tests | 8 PASS, including 40 structural elaborations |
| Memory/controller/generator/execution regression | 284 PASS across 11 suites |
| Correctly selected scalar sequential suite | 5 PASS |
| Operator suite | 95 PASS |
| Exact saved MNIST references | 10 configurations PASS; one unchanged saved integer vector each |
| Board Chisel elaboration and version-10 metadata | 9 configurations PASS |
| Disabled RTL equivalence | P1/P4 scalar, P16 scalar/dual, P32 dual PASS |
| Unchanged enabled P16 RTL equivalence | Scalar and dual PASS |
| Backpressure/reset/order/completion | Covered by the retained memory, dispatcher, execution and initialization regressions |
| Full Python suite | **208/209 PASS, exit 1:** unchanged cleanup test exceeds 30 seconds |

The original broad invocation accidentally selected nonexistent
`generator.SequentialExecutionSpec`; its evidence is retained and the separate
five-test `model.SequentialExecutionSpec` run supplies the intended coverage.
Counts overlap between commands and are not summed as unique tests.

The Python failure is
`test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion`, involving
literal Make path overrides. It predates V10, repeats independently, and is
separate from this Vivado timing failure. A longer-budget diagnostic succeeded
without changing its production cleanup code; it does not turn the official
30-second test into a pass. **The complete software gate remains incomplete.**
No timeout, reference, assertion or unrelated code was changed.

| Configuration | V9 inference cycles | Retained V10 inference cycles | Delta | V10 transaction cycles |
| --- | ---: | ---: | ---: | ---: |
| P32 dual | 154,438 | 154,753 | +315 (+0.204%) | 154,794 |
| P16 dual | 295,326 | 295,326 | 0 | 295,388 |
| P16 scalar | 306,946 | 306,946 | 0 | 307,009 |

No new cycle measurement or latency change results from this investigation.
These are tensor-level simulation measurements, not UART/physical-board
inference or achieved clock-frequency measurements. One vector per configuration
does not establish exhaustive numerical equivalence.

The only newly executed verification is the read-only Python evidence audit:
`python3 -B build/automatic-pipelining-v10-investigation-20261110/audit.py`
— **PASS, exit 0**. It checks identities/source hashes, saved V9 constraint
comparisons, all 128 initialization assignments, four validity declarations,
and archives text evidence. No reference or RTL is regenerated.

## 6. Remaining diagnostics and risks

Before another implementation, inspect the **existing**
`BOARD/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_routed_error.dcp`
read-only in Vivado. Obtain expanded setup paths by endpoint family, detailed
net routes/placement and fanout, regional congestion, and hold paths for the
initialization registers and candidate masks. Specifically inspect the two
long candidate-address nets, the 1,060-load admission/reset cone, Conv replay
control and the traversal → request → initialization cuts. Reports from that
checkpoint require no synthesis or implementation. Binary netlist/physical
databases inside the DCP were not interpreted as text or substituted for STA.

The exact failed project and its five synthesized/opt/placed/physopt/error
checkpoints remain untouched. A separate evidence directory,
`build/automatic-pipelining-v10-investigation-20261110/`, contains `audit.json`,
checkpoint hashes/headers and 61 archived text/identity files. The audit checks
source/RTL/model identity and snapshots existing reports; it does not run a
vendor tool. Earlier V8/V9/V10 evidence remains unchanged.

Existing signoff issues must also remain visible: final `route_drc.rpt` has
warnings, not errors, including CFGBVS, DSP pipelining and RAM async-control
checks (the RAM rule's detail count is capped). Methodology records LUT-driven
async reset, 298 RAM output-register warnings, control-set pressure and large
setup violations. `route_cdc.rpt` reports a CDC-1 on the false-pathed UART RX
first-stage input and CDC-9 for reset synchronization. `check_timing` has no
unconstrained internal endpoints, no missing register clocks and no loops;
the primary clock input and deliberately excepted UART ports still appear in
I/O coverage checks. None is the fatal gate in this run; legal routing and
passing hold/pulse width do not constitute complete timing/CDC/board signoff.
No constraints or exceptions were changed to mask these reports.

## 7. Exact next manual FPGA command

After checkpoint inspection, the following reproduces the unchanged V10
configuration in **new** RTL/project directories, preserving this failed
project. It is a diagnostic repeat, not a claimed timing fix. Run from the
repository root; this command was **not executed** here:

```bash
v10_manual_root="build/automatic-pipelining-v10-manual-$(date -u +%Y%m%dT%H%M%S)-$$"
make fpga-build MODEL=mnist PARALLELISM=32 DUALPORT=true PIPELINING=1 \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8 \
  FPGA_RTL_DIR="$v10_manual_root/rtl" \
  FPGA_BUILD_ROOT="$v10_manual_root/fpga"
```

Keep the existing timing acceptance enabled. Require legal routing plus final
setup/hold/pulse-width reports and constraint/DRC/CDC review before claiming
closure. This investigation stops for manual FPGA work.
