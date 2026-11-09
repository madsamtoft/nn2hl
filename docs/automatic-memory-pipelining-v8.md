# Automatic pipelining V8 investigation

V8 is **incomplete**. Strategy version 8 contains a RAM-response capture
candidate. Its focused hardware protocols, strict saved-reference numerics,
disabled/P16 RTL preservation and synthesis checks pass. Its standard P32 run
now has **legal routing but fails setup timing**. A second consumer-response
boundary passes functional and synthesis checks but fails standard routing, and
is rejected from the retained candidate. A third stage-control boundary is
being evaluated from the legal RAM-capture baseline. Both P16 layouts pass fresh
standard eight-thread routed checks. P32 closure remains incomplete. The required
classification of all 61 historical failing P32 endpoints cannot be performed
from the available [V7 report](automatic-memory-pipelining-timing-closure.md),
which summarizes selected paths. The user confirmed that checkpoints are
unavailable. The fresh V7 baseline failed routing. Its complete error-checkpoint
audit is preserved and classified below. No routed timing improvement is claimed.

## Local preflight, 2026-11-08

The starting revision is `f01fd2c6cc618a94dd60b8bcb6d055eef641e703`, with
pre-existing uncommitted V7 changes. Evidence is retained under
`build/automatic-memory-pipelining-v8-20261108/preflight/`: the starting diff,
status, source/model/reference/constraint hashes, and build/reference logs and
exit codes. The prior write-path experiments were left intact.

The requested machine settings were used unchanged:

```bash
make fpga-build MODEL=mnist PARALLELISM=32 \
  PIPELINING=1 DUALPORT=true \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8
```

Initial invocations exited **2** at `compile-model`: `sbt: command not found`.
The noninteractive PATH omitted the tool setup in the user's interactive
`.bashrc`. The installed tools were subsequently located and loaded explicitly:

```bash
source /mnt/games/Xilinx/2026.1/Vivado/settings64.sh
export PATH="/home/mads/.sdkman/candidates/sbt/current/bin:/home/mads/.local/verilator-5.044/bin:$PATH"
```

The V7 baseline used isolated `baseline-v7/rtl` and
`baseline-v7/fpga` directories under the evidence root. Scala compilation passes.
The installed tools are sbt 1.12.15, Java 17.0.21, Vivado 2026.1 build 6511674
and Verilator 5.044. No dependencies were installed.

Strict reference preflight succeeds:

```bash
python3 -B -m verification.reference.provenance \
  --model mnist_int8 --source integer --tests 1
```

It reports `provenance-validated`, 44 hashed files, 16 expanded nodes and no
missing guarantees. This establishes saved-data consistency, not hardware
numerical correctness. The first P32 saved-model simulation stopped in native
compilation with the documented GCC forced-header/PCH failure. Its log and
generated simulation files are preserved under `baseline-v7/model-p32-gcc-failed`.
A successful retry uses installed Clang with command-line Make overrides
`CXX=clang++ CFG_CXXFLAGS_PCH_I=-include-pch CFG_GCH_IF_CLANG=.gch`.
Strict saved-reference P32 dual simulation passes with verification assertions
and profiling enabled, both with V7 pipelining and with pipelining disabled:

| Fresh baseline | Inference cycles | Transaction cycles | Saved vectors |
| --- | ---: | ---: | ---: |
| V7 enabled | 154112 | 154151 | 1, exact PASS |
| Disabled | 153153 | 153187 | 1, exact PASS |

The enabled per-stage counts match the historical V7 table. Logs, stage/stall
measurements and simulation RTL hashes are preserved under `baseline-v7/`.
Disabled P1/P4/P32 board RTL and enabled P16 scalar/dual board RTL were also
preserved before any pipeline changes. All seven existing focused P32 dual
protocol cases pass, including reset/restart, stalled reservations, physical
write commit and sparse completion. The baseline response-throughput case
completes 32 transactions with 1024 physical reads in 52 cycles. An added
4097-element capacity case also passes at 52 cycles; it retains the same
data/tag/exactly-once assertions while covering a wider physical address.
Accepted-transfer timestamps measure six cycles from request acceptance to
response acceptance for every transaction in that wide-capacity test.
A new P32, 65-output fused Linear/Requantize/ReLU case also passes in the
existing delayed-response, channel-spaced-input, write-stall and reset runner;
its address, numerical, lane-ID and final-result assertions remain intact.
The existing partial-broadcast runner passes at P4 and at P32 with 33 output
channels and a fused quantized tail, including an independently paused lane,
unequal per-lane work and repeated runs with changed input values.
Candidate P32 protocol and exact saved-model results are recorded below.

The fresh P32 synthesis completes at 112467 LUTs, 42123 FFs, 197 BRAM tiles and
520 DSPs. Standard routing fails with 7621 signals reporting routing errors and
9591 node overlaps; the build exits 2. There is no legal routed timing result or
bitstream. Placement (+0.131 ns) and early routing (+0.140 ns) are intermediate
estimates and do not establish closure. These mapping counts differ from the
historical summary; the unavailable historical source/RTL bundle prevents
attributing that difference solely to thread settings. Compare candidates to
this fresh baseline under the same tool/thread/constraint settings.

## Available path evidence and source mapping

The following numbers are transcribed from the V7 investigation, **not newly
measured or independently checked against a checkpoint**. That document retains
the complete historical cycle/resource/stall tables. Its synthesis/implementation
thread settings differ from the eight-thread settings requested here.

| Configuration | V7 inference cycles | Routed WNS / TNS (ns) | Failing setup endpoints |
| --- | ---: | ---: | ---: |
| P16 dual | 295326 | +0.371 / 0.000 | 0 |
| P16 scalar | 306946 | +0.246 / 0.000 | 0 |
| P32 dual | 154112 | -0.153 / -3.343 | 61 |

Source inspection supports these candidate investigations:

| Reported family | Existing source dependency | Missing separation to evaluate |
| --- | --- | --- |
| Linear lane Requantize to result queue: -0.153 ns; 2.623 ns logic, 6.560 ns route; maximum listed fanout 8 | `operators/Requantize.scala`: registered integer/round decision → rounding → output zero point → saturation; `generator/BankedExecutionStage.scala`: core output → two-entry addressed result queue | A narrow elastic output boundary could separate the arithmetic result from the queue's physical destination. It would leave the rounding/saturation logic together; it cannot be assumed to shorten that logic chain. |
| Activation BRAM return to slot/lane result: -0.145 ns; 2.545 ns logic, 7.526 ns route; reported fanout 64 | `memory/BankedActivationMemory.scala`: physical RAM output → buffer select → per-slot/lane returned mask and `Mux1H` → `results`/`arrived` | A per-physical-port response register could separate RAM return from logical reconstruction. The existing response-delivery register is after assembly and does not cut this path. |
| Conv snapshot/cache to MAC: -0.135 and -0.118 ns; first path reported as 94.4% routing | Buffered Conv activation delivery into scalar lane arithmetic | Neither of the above boundaries directly cuts this family. Full path inspection is needed before proposing another boundary within the permitted scope. |

These families do **not** classify all 61 endpoints. Counts, additional
startpoints/endpoints, near-critical families and pipeline coverage remain
unverified; use a fresh routed baseline to obtain complete endpoint evidence.
Increasing request-classification depth would not directly interrupt
the reported Requantize or RAM-return dependencies.

The fused-stream source review identifies a suitable Requantize-output insertion
point inside `ExecutionStage`'s existing `withReset(reset || !active)` scope,
immediately after a selected node's `StreamTensor`. Stage completion already
counts accepted `io.out` with `last`; both banked parents advance result addresses
on that same accepted core output. A narrow elastic data/`laneValid`/`last`
register there could retain completion, backpressure and reset ownership while
leaving the numerical operator unchanged. It would need physical requested-lane
and actual active-replica geometry from the parents: the scalar cores themselves
see parallelism one. This is a supported design option, **not implemented or
physically evaluated** in candidate 1. It would not cut candidate-mask feedback;
its value must be judged against the final routed path families.

### Fresh V7 error-checkpoint audit

The unchanged-source baseline and its routed-error checkpoint are retained in
`build/automatic-memory-pipelining-v8-20261108/baseline-v7/`. Read-only analysis
exports timing, route status, congestion, utilization, coverage, exceptions,
DRC, methodology and CDC reports in `error-analysis/`. All **2168 negative setup
endpoints** have one complete path and a classified JSON record; the counts
below sum to 2168. This is an illegal route: neither its slack nor these counts
represent accepted routed performance or the unavailable historical set of 61.

| Endpoint family | Count | Worst diagnostic slack (ns) | Worst-path logic / routing (ns) | Maximum data-net fanout in family |
| --- | ---: | ---: | ---: | ---: |
| Read candidate mask | 1033 | -2.028 | 1.243 / 10.590 | 518 |
| Other fabric control | 52 | -1.262 | 1.236 / 9.852 | 190 |
| Conv cache/control | 180 | -1.228 | 1.219 / 10.024 | 644 |
| Activation RAM command | 239 | -1.163 | 1.063 / 9.286 | 190 |
| Conv MAC/bias | 179 | -1.074 | 2.230 / 8.390 | 644 |
| Read candidate address | 59 | -1.014 | 0.589 / 10.158 | 190 |
| Conv parameter ROM | 82 | -0.957 | 0.504 / 9.733 | 644 |
| Requantize arithmetic | 88 | -0.898 | 4.651 / 5.954 | 42 |
| Linear datapath | 4 | -0.588 | 0.694 / 9.331 | 911 |
| Write candidate preparation | 139 | -0.510 | 1.009 / 9.380 | 1204 |
| Slot result assembly | 33 | -0.441 | 2.440 / 7.962 | 1168 |
| Requantize output queue | 21 | -0.433 | 2.802 / 6.740 | 8 |
| Read candidate valid | 34 | -0.365 | 1.219 / 8.758 | 518 |
| Read dispatcher | 18 | -0.326 | 0.433 / 9.709 | 1204 |
| Output packet assembly | 3 | -0.310 | 2.144 / 8.129 | 42 |
| Executor control | 1 | -0.219 | 0.379 / 9.120 | 70 |
| Write command control | 1 | -0.186 | 1.219 / 8.717 | 1001 |
| Lane result queue control | 2 | -0.087 | 0.799 / 9.474 | 1001 |

Fanout excludes clock-tree nets. The worst RAM-return assembly path has fanout
64, from `memoryA_dual_2/ram/ram_reg/CLKBWRCLK` to `results_1_0_reg[0]/D`.
The assembly family also includes control paths, explaining its larger family
maximum. The Requantize-output example runs from
`stage_2/stage/lane_8/requant/integerReg_reg[1]/C` into
`stage_2/stage/results_8/ram_data_reg_0_1_0_5/RAMC/I`, with fanout 8.
These reproduce the two historical dependencies, despite the failed route.

The candidate-mask feedback traverses priority, selected address and row
comparison. A simple extra feedback cycle would break the existing assertion
requiring consecutive same-bank issues. That assertion remains active; no such
serialization or arbitration rewrite is introduced.

## Candidate 1: physical RAM-response capture

The planner estimates return wiring as `lanes × banks × slots × dataWidth`.
Capture is selected when existing read eligibility is selected, capacity exceeds
the bank count, and this footprint exceeds 8192 bit connections. The actual
storage width reaches both the fabric planner and board sidecar. Current
four-slot, 8-bit P16 scalar/dual fabrics remain unselected; P32 dual selects it.
Wider words or more slots can select it below P32. The estimate is a deterministic
structural budget, not a prediction of slack or utilization.

Before logical lane reconstruction, one extra free-running register stage
captures each issued physical response's data, encoded slot and broadcast mask.
Data has one narrow copy per reservation slot, enabled only for that slot's
return; masks and identity stay shared per physical port. This cuts the raw
BRAM/buffer-select path before slot/lane muxing and reduces the global data
fanout. Assembly uses captured identity; request reservations remain occupied
until external response consumption. Reset/restart cancels capture validity.
Physical issue arbitration and its consecutive-issue behavior are unchanged.

The new `ram-response` boundary adds one read cycle, with no additional write
latency. Metadata records `data_width`, `ram_response_data_groups` and
`estimated_response_connections`. The enabled P32 plan has four additional read
cycles, two additional write cycles and six boundaries in total. Disabled
elaboration excludes the new registers. Compilation, the planner/structure suite
(two tests), Python identity unit tests (two tests), and all eight P32 dual-port
memory protocol cases pass. The reset/restart case now cancels outstanding work
at offsets zero through seven, covering the added capture stage. Existing
same-bank consecutive-issue, reservation, ordering, padding, tag/data and physical
commit assertions are retained. Strict saved-MNIST verification also passes
(one vector, integer reference, verification assertions and profiling enabled).

For both 65- and 4097-element capacities, the 32-request/1024-physical-read test
takes 60 cycles instead of V7's 52 (+15.38%). Accepted request-to-response latency
is uniformly seven cycles instead of six. Physical issue remains one per port
per cycle when conflicting work is available; retaining the four reservations
for an extra cycle increases the batch's issue span from 46 to 53 cycles.
This is a measured occupancy cost, not a claim that another pipeline stage is
free. Implementation checks remain pending.

The expanded planner/structure rerun passes, including the eight-slot P16
counterexample. Two focused Requantize tests pass under fill, stalls, drain and
reset; its production arithmetic was not changed. Emitted board metadata matches
the actual 8-bit fabric and the new boundary/latency values.

### Disabled and P16 RTL preservation

Regenerated board RTL is identical to the frozen V7 outputs for disabled P1,
P4 and P32 dual, and enabled P16 scalar and dual, after normalizing Scala source
locations in comments and printed assertion diagnostics. Assertion conditions
and message text are otherwise unchanged. All active RTL files and referenced
initialization hashes match. The first comparison normalized only comments and
reported assertion diagnostic line-number differences; that evidence is retained
alongside the successful complete source-location comparison. No synthesis
structure or functional difference was removed by normalization.

This establishes RTL preservation, not a new P16 routed timing measurement.
Strict saved-MNIST verification is rerun with disabled P32 and passes with
153153 inference / 153187 transaction cycles, exactly matching frozen V7.
Enabled P16 dual also passes a fresh exact saved-reference run at
295326 inference / 295388 transaction cycles, matching the documented V7 result.
Enabled P16 scalar passes at 306946 / 307009 cycles, also matching V7 exactly.
The logs and generated simulation RTL for all three reruns are preserved.
The candidate P32 build uses the standard eight-thread settings and isolated
`trial1-ram-return/rtl` and `trial1-ram-return/fpga` outputs. Synthesis and routing
complete; the standard setup gate fails. No recovery passes were added.

| Fresh P32 dual synthesis | LUT | FF | BRAM tiles | DSP |
| --- | ---: | ---: | ---: | ---: |
| V7 baseline | 112467 | 42123 | 197 | 520 |
| V8 RAM capture | 111619 | 43763 | 197 | 520 |
| RAM capture versus V7 | -848 | +1640 | 0 | 0 |
| V8 RAM + consumer capture | 115109 | 46670 | 197 | 520 |
| Consumer capture versus RAM capture | +3490 | +2907 | 0 | 0 |
| V8 RAM + stage control | 112142 | 43853 | 197 | 520 |
| Stage control versus RAM capture | +523 | +90 | 0 | 0 |

These are synthesis mapping results, not routed timing evidence. The read-only
checkpoint audit passes: 1632 capture flip-flops comprise 1024 data bits, 512
reachable mask bits, 64 slot bits and 32 validity bits. Maximum captured-data FF
fanout is 16. There are no direct physical-BRAM-to-assembly timing paths; the
assembly data paths launch at `responseCaptureData` flip-flops. The original
reported BRAM-return path's data fanout was 64. Capture-input and
capture-to-assembly reports, counts and the audit log are retained in
`trial1-ram-return/synth-capture-analysis/`. This proves the intended structural
separation, not legal routed timing closure.

### Candidate 1 standard routed result

All **175455 routable nets are fully routed**, with zero routing errors and zero
overlaps. The standard build exits 2 because setup timing fails; no accepted
bitstream is produced. The preserved checkpoint is named `routed_error.dcp`
because of that timing failure, despite its legal routes. Read-only reports
confirm the following actual post-route results:

| WNS / TNS (ns) | Failing setup endpoints | WHS / THS (ns) | WPWS / TPWS (ns) |
| --- | ---: | --- | --- |
| -1.538 / -855.363 | 3107 | +0.047 / 0.000 | +3.870 / 0.000 |

Hold and pulse width have zero failing endpoints. The internal clock remains
100 MHz; the board input remains 50 MHz. DRC has no errors, with warnings
CFGBVS-1 (1), CHECK-3 (1), DPIP-1 (64), DPOP-1 (414), DPOP-2 (308) and
REQP-1840 (20 reported before its rule limit). Methodology still reports
LUTAR-1, SYNTH-6, TIMING-16 and ULMTCS-1 warnings; none were waived. Full coverage,
CDC, clock interaction, exceptions, congestion and methodology reports are
preserved under `trial1-ram-return/route-analysis/`, alongside hashes, all complete
paths, all endpoint properties and both endpoint/source classifications.
Post-route utilization is 107397 LUTs, 44115 FFs, 197 BRAM tiles and 520 DSPs.

The complete 3107-endpoint source classification is:

| Launch family | Count | Worst slack (ns) | Worst-path logic / route (ns) | Worst-path data-net fanout |
| --- | ---: | ---: | ---: | ---: |
| Shared response-delivery data | 28 | -1.538 | 0.379 / 11.155 | 18 |
| Stage control/reset | 884 | -1.312 | 0.589 / 10.272 | 1205 |
| Other fabric state | 1506 | -1.145 | 1.219 / 9.584 | 32 |
| Other compute/control | 533 | -0.882 | 2.230 / 8.134 | 11 |
| Requantize round/saturate output | 24 | -0.730 | 2.733 / 7.330 | 8 |
| Serializer backpressure | 101 | -0.658 | 1.378 / 9.161 | 1444 |
| Conv cache state | 31 | -0.498 | 1.009 / 8.913 | 74 |

No failing path launches at a physical activation RAM or at the new captured
RAM data/metadata registers. The intended raw-return/assembly cut is therefore
effective for those paths in this run. The worst remaining data path launches
at `fabric/delivery_data_3_reg[6]/C` and ends at
`bridge/serializer/savedData_3_reg[6]/D`; another ends in the Conv cache at
`stage_0/stage/windows/cache/word_67_reg[6]/D`. Routing contributes 96.7% of the
worst path. The legal result cannot be compared as a WNS improvement against the
fresh V7 baseline, whose routes are illegal. The historical -0.153 ns result
also lacks a matching preserved source/checkpoint bundle.

## Candidate 2: consumer response boundary

**Rejected from the retained candidate.** The source, tests and measurements
remain frozen in `trial2-consumer-return/source.tar.gz`. The description below
records that experiment, rather than the current selected hardware.

The routed delivery-data and serializer-backpressure paths justify evaluating
transport buffers at each stage response input and at the final tensor gather.
Selection estimates `lanes × storage width × destinations`, where destinations
are planned stages plus the final gather. More than one destination and a score
above 1024 select the boundary. Current P32 uses eight destinations and scores
2048; current 8-bit P16 scores 1024 and remains unchanged. Wider words or more
destinations can select it below P32. This is a wiring budget, not a slack estimate.

Each selected destination has two explicit payload registers. Data, lane mask
and tag move on accepted transfers. Input readiness depends on registered
occupancy, cutting the live consumer-ready path; steady-state II remains one.
A full buffer releases upstream capacity on the clock after a dequeue. Normal
delivery adds one cycle and supports two buffered responses. Reset/deactivation
cancels occupancy. Final tensor mask/last metadata stays in its accepted-request
FIFO until the corresponding buffered output is externally accepted.

Once a complete response is accepted into transport storage its RAM slot may be
reused; the stored packet owns its data and identity. A consumer-pending interlock
extends `readBusy` and blocks physical completion, buffer swapping and
reconfiguration until every transport buffer drains. Thus early RAM acceptance
cannot release whole-buffer ownership. Existing completion/drain assertions stay
active. The interlock and buffers are absent when unselected.

Metadata records this separately in `consumer_delivery`: selected boundary,
destination count, wiring estimate, one-cycle latency, two slots and registered
readiness. The original memory-interface latency fields keep their scope.
Compilation, planner/structure checks (three), metadata tests (two), and transport
protocol tests (two) pass. The physical completion/reconfiguration fence test and
all five multistage model protocol cases pass, covering scalar/dual layouts,
both input/output stall schedules, repeated inferences and reset with a held
final tensor. Strict saved-MNIST P32 dual verification passes with exact outputs.
The complete Python rerun has 207/208 passes with the same unchanged cleanup
fixture timeout; it is not recorded as a full-suite pass.

Inference takes 154450 cycles (+23 versus candidate 1, +338 versus fresh V7);
transaction latency is 154491 cycles. Stage cycles are
`[12594, 1779, 113352, 899, 25115, 277, 427]`, plus seven transitions.
Read stalls are `[0, 975, 0, 485, 9, 9, 9]`; write stalls, physical reads and
activation conflicts match candidate 1. Full measurements and the simulation RTL
hash are preserved in `trial2-consumer-return/model-p32-result.json`.

Emitted board metadata matches the eight-destination plan. All five disabled/P16
board RTL comparisons pass against frozen V7 with the same source-location-only
normalization and identical initialization hashes. Candidate 1's fresh disabled
and P16 numerical/cycle checks remain applicable after this hardware equality;
these are not repeated numerical runs. New saved-reference P1/P2/P4 checks are
complete for the shared executor change: P1 4701000/4701797, P2
2351700/2352108 and P4 1174308/1174517 inference/transaction cycles, all exact.

Synthesis uses 115109 LUTs, 46670 FFs, 197 BRAM tiles and 520 DSPs. A read-only
mapping/path audit passes: eight consumer buffers contain 2933 FFs, including
2896 payload FFs, with zero RAM/SRL cells. No direct timing path remains from
shared delivery data to serializer/cache registers, or from serializer valid to
fabric registers. Paths into and out of the new storage are present. These are
structural synthesis checks, not routed timing results.

The first standard eight-thread implementation attempt **crashes in placement**
phase 3.9 Fast Optimization with SIGSEGV (11), before producing a placed or
routed checkpoint. Its native trace passes through `libxv_constraints.so`
placed-cell location lookup and `libxv_dlyest.so` / `libxv_timing.so` timing-worker
code. Last reported free physical memory was about 12.7 GB; no OOM-kill evidence
was found in the checked kernel window. No system core dump is available, and
the exact trigger is unproven. Logs, the native crash report and its hash,
synthesis/opt checkpoints and diagnostic records are retained. The build exits
2; this is not a measured timing failure or a routing result.

An unchanged-RTL retry uses the same 8/8/8-thread standard command and a new
`retry1-fpga` root, preserving the first attempt. No implementation directive,
constraint or source workaround has been introduced. It passes the original
crash phase and completes placement. All 37 placement phases completed by both
attempts have matching checksums. The retry finishes at 02:18 on November 9
with **illegal routing**: 482 of 182673 routable nets have routing errors and
318 node overlaps remain. The error checkpoint reports WNS -3.376 ns,
TNS -5746.370 ns and 10059 negative endpoints. WHS is +0.028 ns, THS 0,
WPWS +3.870 ns and TPWS 0. These are diagnostic values from an illegal route,
not timing signoff. Routed-stage utilization is 110561 LUTs, 47370 FFs,
197 BRAM tiles and 520 DSPs. The build exits 2; the full read-only audit exits 0.

Every negative endpoint is classified with source/destination, logic/routing
delay and data-path fanout in `retry1-route-analysis/all-endpoints-classified.json`.
The principal families are read-candidate masks (2484 endpoints, worst -3.376 ns;
1.327 ns logic / 11.954 ns routing, fanout 32), Conv cache/control (3987,
-2.357 ns), slot assembly (722, -2.811 ns), and write preparation (510,
-0.935 ns). Requantize output queues have 28 negative endpoints at worst
-1.168 ns. The newly added consumer registers themselves receive paths as slow
as -2.806 ns, dominated by 12.361 ns routing and only 0.433 ns logic.
DRC includes RTSTAT-6 partial-route conflicts; internal unconstrained endpoints
remain zero. Full families/reports/checkpoint hashes are preserved in
`retry1-classification.log`, `retry1-route-result.json` and
`retry1-evidence-identity.json`. The extra transport storage cuts the intended
logical paths but does not produce a routable implementation. It is not kept
in the next candidate.

## Candidate 3: coherent stage controls

This trial starts from candidate 1, the last legal routed design. Its measured
884 failing stage-control/reset paths include root state to dispatcher reset
at -1.312 ns (0.589 ns logic / 10.272 ns routing; fanout 1205). Registering the
stage's active/running enables and accepted-start pulse together interrupts
that root-state decode path without adding wide payload storage.

The planner selects this boundary for more than one stage and over 128 total
active scalar instances across stages. The current P32 plan has 171 instances;
P16 has 91 and remains unselected. A longer chain at P8 can select it, while a
single wide stage cannot. This is a structural fanout budget, not a P equality
test or slack prediction. Metadata records per-stage scalar instance counts,
the selected `stage-control` boundary and one extra launch clock separately
from memory-interface latency.

Active, running and start advance coherently. The stage starts while transaction
acceptance is still disabled, then runs on the following clock. On transition,
the old stage remains enabled for one trailing clock; a new assertion requires
it to be drained with neither a read nor a write pending. Global reset cancels
all three control registers. Original completion/drain and stream assertions
remain active.

Compilation, three planner checks, two metadata identity tests, four native
layout/pooling protocol cases and the native reset case pass. Each protocol
case covers both stall schedules and repeated models. Reset covers a queued
launch, an accepted read and a final tensor held for 32 clocks, followed by two
exact changed-input inferences each. The first reset test stopped with a
ChiselTest `UnpeekableException`; a test-only observer exposes its nested signals.
Production logic was unchanged for that fix. The original log/source/native
case and corrected passing rerun are preserved, rather than counting the
initial batch as a pass. Both focused Requantize stall/reset tests pass.

Strict saved-MNIST P32 dual verification passes for one vector with exact outputs:
154434 inference cycles and 154474 transaction cycles. This is +7 clocks versus
candidate 1, one per stage; +322 clocks (+0.209%) versus fresh V7, and +0.836%
versus disabled. Stage cycles are
`[12593, 1779, 113337, 899, 25115, 277, 427]`, plus seven transitions. Reads,
read/write stalls and conflicts match candidate 1. Emitted metadata matches
171 scalar instances and the selected control boundary; memory latency stays
four additional read clocks and two additional write clocks.

The full Python check remains 207/208 with only the baseline cleanup timeout.
Source/input identity (113 files), 182 archived source/test/build files and the
diff from candidate 1 are frozen in `trial3-stage-control/`. Its standard P32
8/8/8-thread build has completed synthesis and is in placement. Synthesis uses
112142 LUTs, 43853 FFs, 197 BRAM tiles and 520 DSPs: +523 LUTs / +90 FFs versus
candidate 1. The read-only control audit finds seven active FFs, 74 running FFs
including automatic synthesis copies, and seven accepted-start FFs. There is
no direct root-state-to-stage-reset timing path; paths into the control registers
and from registered active to stage resets are present. The first audit missed
the emitted start-register name prefix; its failed query/report and corrected
passing rerun are both retained. RTL was unchanged. This proves the structural
cut at synthesis, not routed closure.

All five disabled/P16 board RTL comparisons pass with source-location-only
normalization and identical initialization hashes. The fresh P16 routed results
therefore remain applicable to this candidate. Fresh shared-executor saved checks
all pass: P1 4701000 / 4701797, P2 2351700 / 2352108 and P4
1174308 / 1174517 inference/transaction cycles, unchanged from candidate 2.
All 113 frozen production/input identities and 182 archived source/test/build
files still match after these checks.
No P32 routed timing result is claimed yet.

### Candidate 1 cycle and stall measurements

Inference is 154427 cycles versus fresh V7's 154112 (+315, **+0.2044%**), and
disabled's 153153 (**+0.8318%**). Transaction latency is 154467 versus 154151 and
153187 respectively. These are tensor-interface simulation measurements, not
UART/board measurements. Seven stage transitions are included in inference.

| Stage | V7 cycles | RAM-capture cycles | V7 / candidate read stalls | Write stalls, both |
| --- | ---: | ---: | ---: | ---: |
| Conv1 | 12590 | 12592 | 0 / 0 | 11619 |
| Pool1 | 1582 | 1778 | 780 / 975 | 0 |
| Conv2 | 113320 | 113336 | 0 / 0 | 0 |
| Pool2 | 800 | 898 | 388 / 485 | 0 |
| Linear1 | 25113 | 25114 | 5 / 12 | 0 |
| Linear2 | 275 | 276 | 5 / 12 | 0 |
| Softmax fallback | 425 | 426 | 5 / 12 | 0 |

Stage physical-read totals remain `[784, 25088, 6272, 12544, 25088, 128, 30]`;
activation conflicts remain `[0, 784, 0, 392, 0, 0, 0]`. Full lane, parameter,
delivery, occupancy and commit measurements are retained in the simulation log.
The candidate model JSON records the unchanged reference-manifest hash and
generated simulation RTL hash before later runs overwrite simulator output.

The complete Python check was also attempted. The repository environment lacks
PyYAML; using its existing dependencies plus installed system PyYAML runs 208
tests, with 207 passing and one error. The unchanged cleanup test
`test_path_overrides_cannot_redirect_deletion` times out after 30 seconds for its
literal `$(shell false)` Make-variable fixture. This persists with host access;
it is recorded as a failed full-suite check, not hidden or treated as a pass.
No dependencies or cleanup implementation/tests were changed. Logs and exit
statuses for each attempted environment are retained in `trial1-ram-return/`.
A separate disposable-fixture reproduction copies all fixture sources from the
starting commit `f01fd2c` and runs the original test unchanged. It reproduces the
same 30-second timeout without V8 files, establishing that this failure predates
the changes. The script and failure evidence are retained as
`trial2-consumer-return/reproduce-baseline-clean.py` and
`baseline-clean-repro.log` / `.exit`. The real workspace is never cleaned.

The first broader Scala invocation used Treadle for parameter-address, scalar
memory and dispatcher tests. Its 11 parameter-ROM cases failed because Treadle
had no implementation for the Verilog `ParameterMemoryBank` black box. The slow
P8 dispatcher case was then interrupted after a thread dump showed active
interpreter evaluation. The original log, exit status, generated parameter cases
and P8 case are preserved. The complete affected suites pass with Verilator:
**28 tests across three suites**, including all parameter-ROM, scalar memory,
independent-lane, reservation, reset and shared-read broadcast checks through
P8. The initial backend failures are not counted as passing checks.

All nine focused P16 scalar memory cases also pass with 16-bit words, including
the eight-slot sparse/broadcast case, reset/restart, commit barriers and sustained
issues. These geometries select capture below P32, while the unchanged 8-bit
production P16 plans exclude it. Both 33- and 1025-element throughput cases take
60 cycles for 32 requests/512 physical reads, with response latency seven.
All seven matching P32 scalar protocol cases pass too. Both scalar capacities
(65 and 4097) complete 32 requests/1024 reads in 60 cycles with latency seven.
Together these checks cover capture with both physical-port mappings; they do
not establish P32 scalar physical support.

## Protocol requirements for a candidate

An execution output boundary belongs in the existing stage/stream construction
and must carry data, `laneValid` and `last` together. Its upstream acceptance and
downstream delivery must use elastic valid/ready transfers. Lane output address
and completion counters must continue to count the corresponding accepted
results; reset must cancel occupied state. Preserve the operator's exact
centering, multiply, ties-even rounding, zero point and saturation.

A physical-response boundary must capture data with the pending slot and
broadcast mask from the same RAM response. The source-buffer select must refer
to that issued read. Assembly must consume the registered identity rather than
the next live grant. Completion must wait for assembly, and the original slot
must remain reserved through external delivery. Reset/restart must cancel both
pending physical responses and assembly-stage validity. Padding-only requests,
conflicting issues, simultaneous retirement/reacceptance and stalled delivery
need explicit coverage.

Selection extends the automatic planner using width and bank/port/slot/fanout
structure. The RAM capture rule has a legal routed result and verified register
placement in the data path, but that candidate fails setup timing.
Record any future selected execution boundary separately
from memory read/write latency, with the exact per-stage plan emitted in metadata
and checked by RTL identity. The disabled branch must elaborate the original
hardware and retain its cycle behavior.

## Resume and acceptance

The fresh eight-thread **P16 dual-port and scalar routed checks pass**:

| P16 configuration | WNS | WHS | WPWS | Routed LUT / FF | BRAM / DSP | Fully routed nets |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Dual-port | +0.515 ns | +0.048 ns | +3.870 ns | 38620 / 23725 | 165 / 280 | 76649 |
| Scalar | +0.474 ns | +0.036 ns | +3.870 ns | 61087 / 25373 | 165 / 280 | 100959 |

Both have TNS/THS/TPWS zero, zero failing setup/hold/pulse endpoints, all
routable nets fully routed with zero routing errors, and zero unconstrained
internal endpoints. Both standard builds and read-only checkpoint audits exit 0.
The existing UART/reset exception and CDC findings remain: UART1_RX to rxMeta
is reported as CDC-1 with its original false path; the two-stage reset
synchronizer is recognized. DRC has warnings, including CFGBVS-1, DSP pipelining
and limited RAM async-control reports, and methodology retains LUTAR-1/SYNTH-6
plus scalar SYNTH-16 address-collision warnings.
No constraints or waivers were changed. Reports, checkpoint hashes and exact
metrics are in the corresponding `trial2-consumer-return/p16-dual{true,false}-pipeline1/route-result.json`
and `route-analysis/` directories. These are fresh physical checks of the
V7-equivalent P16 hardware; the slack difference from the historical run is not
attributed to the new, unselected boundaries.

The fresh baseline and all failing error-checkpoint paths are preserved. Continue
evaluating one supported boundary at a time: compile and focused protocol/
operator checks, strict saved P32 verification with total/per-stage cycles and
stalls, metadata inspection, synthesis resources and standard P32 routing. Use
the eight-thread command above with isolated RTL/build directories. Retain failed
logs/checkpoints. Target at least +0.2 ns routed WNS, and inspect hold, pulse width,
coverage, route status, DRC/methodology and existing CDC/exception policy. Do not
change constraints, banking, Conv cache organization or implementation directives.

A promising candidate also needs P16 dual/scalar functional and routed checks.
For shared execution changes, run saved P1/P2/P4 regressions and relevant
controller/generator/memory suites; compare disabled RTL and execution cycles
against the frozen starting source. Keep P8 and higher-P structural/simulation
coverage distinct from physical support.

Read/write latency, inference overhead, per-stage stalls and throughput are
measured above, along with synthesis and legal routed results for candidate 1.
Candidate 2 is rejected and candidate 3 evaluation is in progress. P16 RTL
preservation and fresh dual-port/scalar routed timing checks pass for the
unchanged P16 hardware; candidate 3 RTL equality confirms their reuse.
P32 closure remains incomplete.
No commit, push or
board programming was performed.
