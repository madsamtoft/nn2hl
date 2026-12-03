# Automatic pipelining V12: routed timing regression investigation

V12 legally routes but fails final setup timing at **−0.216 ns WNS,
−0.454 ns TNS, six failing endpoint pins**. The worst failure is now
reset distribution into a Linear DSP, not Conv2 snapshot selection.
However, the intended shared **operand** cut was absorbed into distributed
DSP input storage during synthesis. Metadata separation works; operand
separation does not survive in the intended physical form.

This investigation makes **one change**: preserve the automatically selected
shared replay operand register with an RTL `dont_touch` attribute. It adds
no state or pipeline stage and changes no handshake or latency. Its physical
effect remains unmeasured. No synthesis, placement, routing, physical
optimization, bitstream generation, programming, commit or push was performed.

## Evidence and exact final result

Primary log:

```text
vivado/build/mnist_int8/p32-dual-pipeline/xc7a200tfbv484-2/ShengtengMiniTop/board/logs/build-20261110T104824-3949446.log
```

`BOARD` below denotes the directory above `logs/`. The corresponding final
reports are `BOARD/reports/route_timing.rpt` and
`BOARD/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_timing_summary_routed.rpt`.
Both agree with fresh read-only STA on the routed error checkpoint:

| Final check | V12 result |
| --- | ---: |
| Setup WNS / TNS | **−0.216 / −0.454 ns** |
| Setup failing / total endpoint pins | **6 / 158,789** |
| Hold WHS / THS | **+0.036 / 0 ns** |
| Hold failing / total endpoint pins | **0 / 158,789** |
| Pulse-width WPWS / TPWS | **+3.870 / 0 ns** |
| Pulse-width failing / total endpoint pins | **0 / 57,187** |
| Routable / fully routed nets | **178,652 / 178,652** |
| Routing errors / failed nets / unrouted / partially routed / overlaps | **0 / 0 / 0 / 0 / 0** |
| Build acceptance | **Failed post-route setup gate** |

The router estimate of −0.216 / −0.472 ns and +0.033 ns hold is not final
STA. Final TNS improves by 0.018 ns and WHS by 0.003 ns relative to that
estimate. `route_design` completes successfully at primary-log line 13393;
the setup gate fails at line 13462. The `_routed_error.dcp` filename records
that gate failure, not illegal routing. There are 57,183 generated-clock
pulse-width endpoints plus four on the input/feedback clocks.

Evidence is preserved in `build/automatic-pipelining-v12-timing-20261110/`:
`snapshot/` contains copied final reports, the primary log, synthesis DCP and
routed DCP; `checkpoint-reports/`, `operand-analysis/` and
`operand-analysis-routed/` and `data-stage-reports/` contain the read-only queries. The inspected routed
checkpoint was copied from:

```text
BOARD/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_routed_error.dcp
SHA256 4263cd1f20249b387930b74b0278e8477f2100454ad874cfa4ed60295af7aecd
```

V12 source provenance was accepted as established and was not reinvestigated.
The checkpoints identify Vivado 2026.1 build 6511674, `xc7a200tfbv484-2`,
Mini top and the existing 100 MHz generated clock. V11 comparisons reuse
[the preserved V11 investigation](automatic-pipelining-next-timing-investigation.md)
and its text/path evidence; its original binary DCP is no longer available.
These are family comparisons between different placements, not controlled
reroutes of an identical netlist.

The initial sandboxed Vivado launcher exited 42 for license discovery; the
licensed census exited 0. The first operand-inspection script exited 1 because
it requested timing to the absent `replay_operand` cell, after successfully
exporting synthesis properties. A separate routed-only inspection completed
with exit 0. These diagnostic failures remain recorded; they are not FPGA
build attempts. Scripts only open existing checkpoints and query/report them.

## V11 versus V12: what physically changed

| Measurement | V11 final | V12 final |
| --- | ---: | ---: |
| WNS / TNS (ns) | −0.020 / −0.020 | **−0.216 / −0.454** |
| Failing setup endpoint pins | 1 | **6** |
| WHS / hold failures | +0.036 ns / 0 | +0.036 ns / 0 |
| Endpoint pins below +0.200 ns, including failures | 132 | **186** |
| Routed LUT / FF | 110,829 / 46,045 | 110,189 / 45,921 |
| BRAM tiles / DSP | 197 / 520 | 197 / 520 |
| Occupied slices | 93.62% | 93.44% |
| Unique control sets | 3,053 | 3,024 |
| Global vertical / horizontal routing use | 44.7346% / 46.9499% | 42.3233% / 48.8557% |

WNS regresses by **0.196 ns**. Neither lower LUT/FF/control-set counts nor
lower vertical routing use establishes timing improvement. Horizontal use
increases. Router effective congestion levels N/S/E/W are **4/4/4/5** versus
V11's **5/4/5/4**. Read-only design analysis retains level-5 hotspots dominated
by the activation fabric and, in one northern short-wire region, Conv2 cache.
Its placer-final/initial-router tables are historical estimates inside the
routed checkpoint, not final routing utilization percentages.

The failing reset/control cones already existed in V11. This run demonstrates
a change in the worst physical paths, not that replay capture created new reset
logic. A single V11/V12 placement pair cannot attribute the 0.196 ns regression
specifically to token clock load, capture fanout or one placer decision. Resource
percentages above use the original final-route report's availability denominator.

The former Conv2 family still has little margin:

| Snapshot-selection representative | V11 | V12 |
| --- | --- | --- |
| Source under `stage_2/stage/windows/` | `tap_reg[1]_rep__1/C` | `tap_reg[1]_rep__4/C` |
| Destination under `windows/cache/` | `accumulator_reg_i_13__18_psdsp/D` | `accumulator_reg_i_22_psdsp_3/D` |
| Slack | −0.020 ns | **+0.089 ns** |
| Logic / routing delay | 1.564 / 8.097 ns | **1.557 / 8.449 ns** |
| Total data delay | 9.661 ns | **10.006 ns** |
| Logic levels | 7 | 7 |
| Clock skew | −0.206 ns | **+0.249 ns** |
| Source / destination LOC | `SLICE_X28Y200` / `SLICE_X139Y78` | `SLICE_X137Y197` / `SLICE_X145Y42` |
| Tap-net fanout | 117 | 116 |
| Long selected-data net fanout / delay | 74 / 4.705 ns | **32 / 4.236 ns** |

The V12 representative passes by 0.109 ns more, but data delay is actually
0.345 ns longer. Approximately 0.455 ns better skew explains that margin
change within reporting precision. This is not evidence of a new local
selection-to-shared-register cut. V12 selection occurs around
`SLICE_X126Y232`, `SLICE_X130Y206` and `SLICE_X119Y201`, then crosses to
`SLICE_X145Y42`. Seven Conv2 selection endpoints remain below +0.200 ns.
Different bit/replica representatives limit causal attribution of small deltas.

## Replay-token boundary audit

The source boundary in
[`BufferedConvStage.scala`](../src/main/scala/generator/BufferedConvStage.scala)
owns operand, tap, group, position and valid together. Snapshot selection is
owned by [`ConvWindowStorage.scala`](../src/main/scala/memory/ConvWindowStorage.scala);
accepted traversal is owned by
[`BufferedConvControl.scala`](../src/main/scala/control/BufferedConvControl.scala).
[`Conv.scala`](../src/main/scala/operators/Conv.scala) captures each lane's
accepted input alongside its synchronous parameter read.

The mapped implementation answers the six boundary questions as follows:

1. **Original path interrupted?** Not in its intended physical sense. The
   complete selection mux still drives distant operand storage before any
   shared fabric capture. The family now passes narrowly, while reset and
   arithmetic paths become the actual failures.
2. **Token survives?** Its metadata does: routed `replayValid`, nine tap bits,
   eight position bits and group plus one group replica are 20 FDRE cells.
   There is **no standalone replay-operand cell in either synthesis or routed
   DCP**, including an `ORIG_CELL_NAME` query. A sampled Conv2 MAC has
   **AREG=2 / ACASCREG=2** in synthesis and after routing. Its CEA1 net is the
   shared replay capture enable; CEA2 is the independent lane operand enable.
   Sequential token latency survives as distributed DSP A1 storage followed
   by lane A2 storage. After physical optimization, 15 lane DSPs retain AREG=2;
   17 have AREG=1 with the preceding storage extracted into fabric. It was not
   functionally deleted or replaced by a bypass.
3. **Selection → token capture timing?** Operand capture is distributed, with
   worst slack **+0.089 ns**, 1.557 ns logic and 8.449 ns routing. The observed
   endpoint is an FDRE with `PHYS_OPT_MODIFIED=DSP_REGISTER_OPT`, reset tied
   low, and CE on the shared replay-capture net. Its Q drives lane-10 DSP A[0]
   at `DSP48_X7Y12`. Its D net has 32 sinks: 15 direct DSP A pins and 17 extracted
   FDRE D pins. Thus physical optimization pulls some DSP storage back into
   fabric, but near individual consumers rather than into one shared cut.
4. **Token → lane operand capture timing?** The extracted operand-storage →
   lane-DSP query passes at **+5.666 ns** worst, zero levels, 0.348 ns logic /
   3.790 ns route, from `cache/accumulator_reg_i_18_psdsp_2` to lane-24 A[4].
   For the remaining lanes, both registers are inside the same AREG=2 DSP.
   There is no single shared operand Q launch point in this build. Reporting
   only cells named `replay*` would omit the absorbed data path. The worst surviving metadata/valid
   path into lanes is **+2.042 ns**, replay-valid → lane-29 `operands_last/D`,
   two levels, 0.589 ns logic / 7.324 ns route. This does not prove that the
   intended shared-operand broadcast was implemented.
5. **Metadata → parameter ROM addresses?** Passes comfortably: tap[2] →
   weight-7 `ADDRARDADDR[6]` is **+1.784 ns**, zero combinational levels,
   0.379 ns logic / 7.544 ns routing, fanout 34, from `SLICE_X139Y119` to
   `RAMB18_X7Y16`. The corresponding V11 family worst was
   **+0.026 ns**. Snapshot → parameter queries have no path: registered
   metadata provides the intended separation. Weight-ROM return → MAC remains
   a different low-margin family at **+0.030 ns**.
6. **New capture control or fanout failure?** None is observed in replay control.
   The worst path into named token registers is lane-25 result-queue state →
   replay-tap CE at **+2.612 ns**, six levels, 1.193 / 5.825 ns logic/route.
   Snapshot-prepared → metadata CE is **+3.713 ns**. The extracted operand
   capture-enable net has 223 sinks, but does not fail the complete census.
   Metadata placement is around X125–139/Y84–119, away from snapshot selection.

The regression therefore has **both** a new worst bottleneck and an incomplete
physical realization of the original optimization. It is inaccurate either to
blame negative WNS on the original Conv2 path or to claim that a shared operand
boundary physically solved it. Metadata separation is a measured success;
operand locality remains unestablished.

## All failing and low-margin families

`get_timing_paths -delay_type max -slack_lesser_than 0.2 -nworst 1
-max_paths 1000000` returns **186 distinct endpoint pins**, including **six
failures and 180 passing pins**. No query cap was reached. Each endpoint is
classified by its worst returned path; alternate fanins are not double-counted.
`checkpoint-reports/within-0p2.tsv` contains every pin, delay, fanout and LOC;
`within-0p2.rpt` has detailed paths and `path-summary.json` has the classification.

| Family | Pins < +0.200 ns | Failures | Worst slack | Worst logic / route | Levels / max data-net fanout |
| --- | ---: | ---: | ---: | ---: | ---: |
| Root reset → stage reset/control | 20 | **2** | **−0.216** | 0.589 / 9.437 | 2 / 1,008 |
| Root reset → response-delivery capture CE | 98 | **3** | **−0.066** | 1.324 / 8.384 | 9 / 800 |
| Requantize DSP output → integer register | 24 | **1** | **−0.025** | 4.651 / 4.963 | 1 / 1 |
| Conv2 parameter ROM return → MAC | 5 | 0 | +0.030 | 2.233 / 4.202 | 1 / 11 |
| Conv1 snapshot → operand capture | 1 | 0 | +0.036 | 1.135 / 8.410 | 4 / 75 |
| Read-candidate valid → mask preparation | 10 | 0 | +0.044 | 1.737 / 7.940 | 8 / 43 |
| Arithmetic result → Requantize DSP input | 8 | 0 | +0.053 | 1.984 / 7.227 | 1 / 31 |
| Conv2 snapshot → distributed operand capture | 7 | 0 | +0.089 | 1.557 / 8.449 | 7 / 116 |
| Saved request address → candidate mask | 5 | 0 | +0.118 | 1.225 / 8.407 | 5 / 32 |
| Write-candidate address/data preparation | 6 | 0 | +0.135 | 1.785 / 8.081 | 8 / 124 |
| Read head → activation-RAM address | 2 | 0 | +0.189 | 0.853 / 8.204 | 4 / 91 |
| **Total** | **186** | **6** | **−0.216** | | |

Delays and slack are ns. Fanout is the maximum data-net fanout on the listed
family representative, not clock fanout or a module-wide maximum.

All six failures, with `design_/network/executor/banked/` omitted from endpoints:

| Source | Endpoint | Slack (ns) |
| --- | --- | ---: |
| `design_/modelReset_reg/C` | `stage_4/stage/lane_26/linear/core/io_out_bits_data_0/RSTB` | −0.216 |
| Same | Same DSP, `RSTA` | −0.128 |
| Same | `fabric/delivery_data_6_reg[6]/CE` | −0.066 |
| `stage_0/stage/lane_6/requant/product/CLK` | `stage_0/stage/lane_6/requant/integerReg_reg[2]/D` | −0.025 |
| `design_/modelReset_reg/C` | `fabric/delivery_data_26_reg[3]/CE` | −0.010 |
| Same | `fabric/delivery_data_26_reg[5]/CE` | −0.010 |

TNS uses unrounded tool values; summing the printed three-decimal slacks need
not reproduce −0.454 ns exactly.

**Reset distribution:** The worst route goes from `SLICE_X89Y120` through
LUTs at `SLICE_X83Y120` and `SLICE_X50Y7` to `DSP48_X7Y4`. Its successive
data nets have 522, 1,008 and 11 loads and delays 0.595, 4.047 and 4.795 ns.
Routing is **94.125%** of total data delay. The small final fanout does not
make its long physical route cheap. This maps to the root synchronous model
reset, registered stage-active gating in `BankedModelExecutor`, and per-lane
active/reset gating in `StageScheduler`; it is not a new replay-token CE path.
V11 reset distribution already had only +0.082 ns family margin.

**Response delivery:** Reset reaches the selected stage's response-ready logic,
then `io.response.fire`, next-head lookahead, completion selection and the
256-bit delivery capture enable. The −0.066 ns path crosses nine LUT levels;
86.362% of delay is still routing. A root-reset-derived net has 800 loads,
and the final enable has 256 loads. This is a combinational acceptance/enable
cone as well as a distribution problem. Adding a valid register without
preserving head ownership and same-edge response replacement would change
memory semantics. V11's saved top-1,000 census contains the same
`delivery_data_6_reg[6]/CE` endpoint at **+0.374 ns**, from registered
`stageRunning_6`, with 9.288 ns data delay and capture at `SLICE_X92Y157`.
V12's worst source at that endpoint is root reset, with 9.708 ns data delay
and capture at `SLICE_X61Y126`. This is a changed worst fanin and physical
implementation of an existing acceptance cone.
By contrast, actual **response assembly into `results`** has
no endpoint below +0.200 ns; a targeted query finds **+0.829 ns** worst,
0.853 / 7.929 ns logic/route, four levels, from captured RAM response validity.
V11's +0.163 ns initialization/assembly family should not be conflated with
the newly failing delivery-CE cone.

**Candidate preparation:** Request-address → mask is +0.118 ns versus V11
+0.035 ns, but valid → mask is now the tighter +0.044 ns. Both selection depth
and distributed wiring matter; representative route fractions are about
82–87%. A mask-to-mask-only query is +0.779 ns and would miss the tighter
valid-source paths. Candidate-local ownership remains intact.

**Arithmetic and parameter returns:** The failing Requantize path has just one
reported DSP level, but **4.651 ns logic delay**, so level count alone is
misleading. It travels from `DSP48_X7Y94` to `SLICE_X51Y227` with 4.963 ns
route delay, fanout one. This is a DSP/output-placement limitation with
substantial intrinsic delay, not a wide reset net or snapshot mux. Conv2
weight-31 return runs from `RAMB18_X8Y0` to `DSP48_X6Y24`; logic/route are
2.233 / 4.202 ns with BRAM/DSP endpoint requirements. Registered metadata
addresses do not solve that separate return path.

Hold passes at +0.036 ns. The worst path is stage-3 lane-8 registered output
→ result-queue distributed RAM, zero logic levels, 0.141 / 0.055 ns logic/route.
Coverage reports have zero unconstrained internal endpoints, missing register
clocks, multiple clocks or combinational/latch loops. Existing RESET/input and
false-pathed UART I/O coverage findings remain. CDC retains the first-stage
UART CDC-1 and synchronized-reset CDC-9 findings. Methodology retains LUT-driven
async-reset, 298 RAM-output-register warnings and control-set pressure; DRC
retains CFGBVS/DSP/RAM warnings. These were not waived or changed.

## The one implemented improvement

Only production file
[`BufferedConvStage.scala`](../src/main/scala/generator/BufferedConvStage.scala)
changes. A FIRRTL `AttributeAnnotation` emits:

```verilog
(* dont_touch = "yes" *)
reg [7:0] replay_operand;
```

The width above is the measured MNIST emission, not a source constant. The
attribute applies to the operand leaf of an already selected replay token.
`MemoryPipelining.replayPlan` still selects using actual active consumer count,
tap count and bit width, with pipelining enabled. Disabled and unselected
geometries elaborate no attribute or token. No P32/model-name condition is added.

The purpose is to prevent absorption of this specific shared fabric cut into
lane DSP A1 registers. No metadata, snapshot array, arithmetic core or hierarchy
is frozen. AMD documents that RTL `DONT_TOUCH` carries into implementation;
it also warns that preservation can inhibit useful optimization and worsen
timing or area. See [Vivado 2026.1 UG901](https://docs.amd.com/r/en-US/2026.1/ug901-vivado-synthesis/DONT_TOUCH)
and [UG912](https://docs.amd.com/r/en-US/ug912-vivado-properties/DONT_TOUCH).
This is why preservation is limited to the existing operand cut.

Register count, reset, capture enable, independent acceptance tracking, stable
token assertion, simultaneous replacement, parameter ROM enable/address
alignment, memory ownership and drain behavior remain unchanged. The strategy
metadata stays version 12 because selection rules and transaction boundaries
are unchanged. RTL/source identities distinguish this physical preservation
candidate from the original V12 build.

During software verification, HEAD advanced outside this investigation's actions
from `f423c4e` (`V12`) to `abf12ef` (`V13`). That commit already contains this
operand attribute and an earlier draft of this report. The hardware file remains
identical to the tested candidate; only the report was subsequently completed.
No commit or push command was issued here, and the external commit was left intact.

## Software verification

`verify.sh` and `collect-results.py` in the evidence directory completed the
checks below. Every selected Scala suite ran nonzero cases; none failed,
aborted, canceled, was ignored or remained pending. Trusted references were
reused without regeneration. No dependency was installed.
The initial sandboxed sbt launch exited 1 because its existing cache lock was
read-only; the permitted rerun completed compilation and the software runner
with exit 0. `launch-errors.json` records that launcher failure separately.

| Executed check | Result |
| --- | --- |
| `sbt compile` | **PASS**, exit 0 |
| Planner/structure and independent-lane Conv stall/reset tests | **8 PASS across 2 suites**, exit 0 |
| Memory/controller/generator/execution regression | **255 PASS across 11 suites**, exit 0 |
| `make test-operators` | **95 PASS across 14 suites**, exit 0 |
| Strict saved-reference MNIST | **9 configurations PASS**, one unchanged integer vector each; legacy references off, assertions enabled |
| Isolated Mini board RTL elaboration | **9 configurations PASS**, no vendor implementation |
| Disabled RTL equivalence | **PASS**: P1/P4 scalar, P16 scalar/dual, P32 dual |
| Enabled unselected P16 RTL equivalence | **PASS**: scalar and dual layouts |
| Enabled selected P32 RTL comparison | **PASS**: scalar and dual layouts differ only by the one replay-operand attribute |
| Pipeline metadata / RAM initialization comparison | **PASS**, identical to V12 in all nine emissions |
| Protected source/artifact hash audit | **PASS**, all 74 unchanged |
| Full Python suite | **210/211 PASS, exit 1**, existing cleanup timeout |

The 11 regression suites are `memory.BankedActivationMemorySpec`,
`generator.BankedReadDispatcherSpec`, `model.ParallelExecutionSpec`,
`model.ParallelConvSpec`, `model.SequentialExecutionSpec`,
`generator.SchedulingPlanSpec`, `generator.DirectMemoryReadSpec`,
`operators.ParameterAddressSpec`, `memory.TensorMemoryTest`,
`controller.PoolAddressSpec` and `controller.ReadLayoutSpec`. Focused cases
include the selected P32 partial channel-group fixture, independent lane
backpressure, stable pending replay, output stalls and cancellation/restart.
Focused tests overlap regression coverage; counts are not summed as unique tests.

RTL comparison normalizes only source-location comments and assertion diagnostic
line numbers. Seven configurations are otherwise identical. In the two selected
P32 emissions, removing the single `dont_touch` annotation makes every active RTL
file identical to the frozen V12 emission. Hardware expressions, reset/enables,
assertion conditions/messages and RAM initialization remain compared. The selected
token still has 27 declared bits; the attribute is attached only to its 8-bit
operand in these emissions. This is finite structural equivalence plus simulation,
not a formal proof over all geometries or a mapped-register guarantee.

### Cycles against the confirmed V12 baseline

| Configuration | V12 inference cycles | Preservation candidate | Delta |
| --- | ---: | ---: | ---: |
| P32 dual, enabled | 154,754 | **154,754** | **0** |
| P16 dual, enabled | 295,326 | 295,326 | 0 |
| P16 scalar-bank, enabled | 306,946 | 306,946 | 0 |
| P1, enabled | 4,701,000 | 4,701,000 | 0 |
| P2 scalar-bank, enabled | 2,351,700 | 2,351,700 | 0 |
| P4 scalar-bank, enabled | 1,174,308 | 1,174,308 | 0 |
| P32 dual, disabled | 153,153 | 153,153 | 0 |
| P16 dual, disabled | 294,210 | 294,210 | 0 |
| P16 scalar-bank, disabled | 305,161 | 305,161 | 0 |

**P32 dual enabled remains 154,754 inference cycles: delta 0 (0%).** Its
transaction count remains 154,795. All nine configurations also retain their
V12 transaction cycles, per-stage cycle/stall counters, lane acceptance counts,
parameter/delivery traffic, physical read/write counts, slot occupancy and
commit-latency measurements exactly. The P32 model retains 69,934 stage physical
reads and 47,188 stage physical writes, plus 784 initial loading writes.
These are tensor-interface simulation measurements, not UART latency or FPGA
execution measurements. `model-results.json`, `scala-results.json`,
`rtl-inspection.json` and `protected-integrity.json` contain the checked records.

The separate Python error is
`test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion`: its
unchanged subprocess limit expires after 30 seconds. Pipeline-metadata tests
in that same official run pass. Existing system PyYAML was exposed through
`PYTHONPATH`; nothing was installed. The cleanup error and exit 1 are preserved
in `python-all.log` / `python-all.exit`; no test, assertion or timeout was weakened
and no alternative rerun was substituted. The complete software gate therefore
remains incomplete despite passing the hardware/model/RTL checks.

## Expected benefit, limits and next manual build

The expected benefit is giving the snapshot mux one shared fabric capture
destination, then giving the registered operand a separate interval for lane
broadcast. The current route proves that synthesis absorption defeated this
intent. Preservation addresses that measured mechanism without increasing
pipeline depth. It does not force placement near the cache, guarantee lower
fanout delay, or establish routed improvement.

Root-reset delivery, memory-response acceptance and Requantize remain independent
closure risks. This candidate directly addresses none of the six current failing
pins. The next route may still fail on those families even if operand locality
improves. Preserving the operand can also inhibit replication, add fabric clock/CE
loads, change DSP packing and provoke hold repair. A second hardware hypothesis
is deliberately not mixed into this experiment.

After the manual build, check that the attributed operand survives synthesis and
physical optimization as shared fabric storage. Report selection → operand D,
operand Q → lane capture, capture CE, token metadata → ROM addresses, and
parameter returns separately. Reconcile a complete sub-+0.200 ns census against
final setup/hold/pulse-width summaries, legal routing and the existing
constraint/CDC/DRC checks. Do not infer success from register names alone or from
an intermediate router estimate.

Run manually from the repository root. This command was **not executed** here;
fresh RTL/build paths preserve the analyzed V12 project and checkpoint:

```bash
source .venv/bin/activate
source /mnt/games/Xilinx/2026.1/Vivado/settings64.sh
export XILINXD_LICENSE_FILE=/home/mads/.Xilinx/Xilinx.lic
export PATH="/home/mads/.sdkman/candidates/sbt/current/bin:$PATH"
v12_preserve_root="build/automatic-pipelining-v12-preserve-manual-$(date -u +%Y%m%dT%H%M%S)-$$"
make fpga-build MODEL=mnist PARALLELISM=32 DUALPORT=true PIPELINING=1 \
  FPGA_RUNTIME=native \
  FPGA_VIVADO_LINUX=/mnt/games/Xilinx/2026.1/Vivado/bin/vivado \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8 \
  FPGA_RTL_DIR="$v12_preserve_root/rtl" \
  FPGA_BUILD_ROOT="$v12_preserve_root/fpga"
```

Keep timing acceptance enabled. Software simulation, structural equivalence,
routed timing and physical board support remain distinct evidence.
