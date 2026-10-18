# P=8 complete-model validation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

This milestone validates the existing eight-lane architecture after the
[P=4 shared-control change](parallel-shared-control.md). Initial production
elaboration passed without source changes. No operator, scalar arithmetic,
parameter delivery, memory banking, clock constraint or timing exception was
changed. All 17 saved MNIST node/model comparisons pass, with **589,249 complete-model
cycles**, a **1.99174×** speedup over P=4. The design fully routes and fits the
device, but **fails 100 MHz setup timing: WNS −1.764 ns**. P=8 is functionally
supported and is **not production-ready at 100 MHz**.

## 1. Structural support and compatibility

The unmodified generator command was:

```bash
sbt -Dnn2hl.verify=false -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 \
  'runMain top.FPGATop mnist_int8 8 100000000 115200'
```

The instance traversal of production FIRRTL starts at `FPGATop`, counting
instances rather than module definitions. Every learned partition is decoded
from its actual HEX file and compared with its original neuron/channel slice.
See structure.json (`build/parallel-p8/structure.json`; historical path),
check-structure.py (`build/parallel-p8/check-structure.py`; historical path) and
initial-elaboration.log (`build/parallel-p8/initial-elaboration.log`; historical path).

| MNIST stage | Scalar head instances | Complete outputs per lane |
| --- | ---: | --- |
| Conv1 + ReLU/Requantize | 8 | 3,136 each |
| Pool1 | 8 | 784 each |
| Conv2 + ReLU/Requantize | 8 | 1,568 each |
| Pool2 + tail | 8 | 392 each |
| Main Linear + tails | 8 | 16 each |
| Final Linear + tails | 8 | 2/2/1/1/1/1/1/1 |
| Softmax | 1 | 10 on lane 0; seven inactive lanes |

There are **16 activation-bank instances**, each 3,136 signed INT8 rows:
25,088 entries per ping-pong buffer, 50,176 total rows / 401,408 logical bits.
This is partitioning of the original capacity. Exactly **64 parameter ROMs**
contain 421,408 INT8 weights and 234 INT32 biases (3,378,752 bits), with no
full-ROM copies inside lanes. All 64 partitions reconstruct exactly.
Conv/Linear/MaxPool total head counts are 16 each; 40 scalar Requantize
instances are distributed across the compatible tails. No `StoredConv` or
`StoredLinear` is instantiated in the banked executor.

Address mapping remains `bank = address[2:0]`, `row = address >> 3`
([ActivationBank.scala](../../src/main/scala/memory/ActivationBank.scala):31–43).
`StagePlan.laneWork` assigns `lane, lane+8, ...` at elaboration;
[LaneTraversal.scala](../../src/main/scala/control/LaneTraversal.scala) and
[ConvLaneTraversal.scala](../../src/main/scala/control/ConvLaneTraversal.scala)
preserve complete reductions and physical layouts. Masks and counters use
the requested lane count / `log2Ceil`, not fixed two-/four-lane slices.
The four fabric slots are intentional, independent of P; dispatcher metadata
depth is 16, operand credits eight/lane and result depth two/lane. Global
completion still counts accepted results and waits for physical commit/read
drain, independently of lane-local `last`.

Production provenance is revision `8dea73069cd6fc1a718468dc44fc612e8cbe7301`.
All 69 recorded production/configuration files, all five saved FPGA outputs
and all parameter initialization files remain identical to their initial
identities; configuration.json (`build/parallel-p8/configuration.json`; historical path)
records generation, simulation and implementation settings. The exact test
and existing-document patch is preserved as `validation.patch`.

No production compatibility fix was required. Tests were extended by adding
P=8 to existing parameter lists. Two fabric fixtures previously sized for
four-lane addresses now use `max(oldCapacity, P*P+1)` so a fully conflicting
request at address `(P-1)*P` remains legal. Their P=1/2/4 capacities and traffic
are unchanged. These are test-fixture corrections, not hardware changes.

## 2. Exact functional verification

**161 distinct focused cases pass**, including 41 explicitly named P=8
cases. The six existing suites cover:

- Conv channel/row crossings, odd shapes, stride/padding, entirely padded
  windows, empty lanes, INT32 wrap, shared kernels/distinct biases,
  independent scalar stalls and delayed spaced responses.
- Linear partition reconstruction, uneven/empty neuron assignments, signed
  reductions, chained and separately stored tails, delayed responses and reset.
- MaxPool rectangular stride/padding conflicts, tensor-layout aliases,
  compaction, view-only gathering and repeated transactions.
- Bank conflicts, equal-read broadcasts, queue saturation/recovery, stable
  held responses/writes, simultaneous retirement/refill, reset/restart with
  outstanding work and final-write ownership fencing.

Evidence: focused.log (`build/parallel-p8/focused.log`; historical path),
`focused-reports/`, delayed-linear-p8.log (`build/parallel-p8/delayed-linear-p8.log`; historical path)
and focused-counts.json (`build/parallel-p8/focused-counts.json`; historical path).
Suite names are `generator.BankedReadDispatcherSpec`,
`memory.BankedActivationMemorySpec`, `controller.LaneTraversalSpec`,
`model.ParallelExecutionSpec`, `model.ParallelLinearSpec` and
`model.ParallelConvSpec`. Existing P=1/2/4 dispatcher, physical activation-read and Conv parameter
fingerprints match the accepted P=4 milestone
(lower-p-trace-comparison.json (`build/parallel-p8/lower-p-trace-comparison.json`; historical path)).

The P=8 dispatcher stress witnesses 16 simultaneous metadata retire/refill
clocks. Broadcast delivery uses ten physical reads for 72 scalar operands
while lane 0 stalls and other lanes drain independently. The addressed-write
stress commits all 257 unique destinations despite 138 stalled-write clocks.
The independent Conv parameter stress deliberately creates conflicts:
290 weight reads + 286 avoided reads serve 576 taps, with 560 parameter
lane-wait clocks; repeated runs have identical fingerprints. These stress
traffic patterns differ from MNIST and are not model scaling measurements.

MNIST uses the same saved seed-42 integer vector, batch one, fractional
precision 32/24 and Verilator 5.044 as P=1/2/4. No reference regeneration,
extraction or training was performed. The 46 saved MNIST artifact/reference
hashes match the accepted baseline
(mnist-input-identities.json (`build/parallel-p8/mnist-input-identities.json`; historical path)).
The integer reference differs from original ONNX at one output by one;
hardware acceptance requires exact equality to the saved integer results.
The exact complete-model invocation was:

```bash
sbt -Dsimulator=verilator -Dnn2hl.verify=true \
  -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 \
  -Dmodel=mnist_int8 -Dtests=1 -Dparallelism=8 \
  'set Test / parallelExecution := false' \
  'testOnly generator.ModelReferenceTest top.ModelTopTest'
```

P=1/2/4 focused cases ran again; complete lower-P MNIST runs are reused from
the accepted baseline because production sources and their inputs are unchanged.
No new lower-P complete-model run is claimed.

## 3. Stage/model performance and efficiency

All **17 saved comparisons pass**: 16 expanded nodes and the complete model,
each using one unchanged vector. Together with the focused tests, this is
**178 distinct successful cases**. Evidence:
mnist-p8.log (`build/parallel-p8/mnist-p8.log`; historical path), `model-reports/` and
model-cycles.json (`build/parallel-p8/model-cycles.json`; historical path).

The model takes **589,249 cycles**, versus P=4's 1,173,628: **1.99174× speedup**,
99.587% efficiency relative to another ideal doubling. Relative to P=1's
4,701,797 cycles, speedup is **7.97930×** and eight-lane parallel efficiency
is **99.741%**. At the target 100 MHz this would correspond to 5.89249 ms;
that is a cycle-derived estimate conditional on timing acceptance, not a
measured board latency.

| Stage | P=4 cycles | P=8 cycles | Speedup over P=4 | Efficiency versus P=1 / 8 |
| --- | ---: | ---: | ---: | ---: |
| Conv1 + tails | 56,462 | 28,238 | 2.000× | 99.953% |
| Pool1 | 7,851 | 3,931 | 1.997× | 119.664% |
| Conv2 + tails | 903,182 | 453,647 | 1.991× | 99.545% |
| Pool2 + tails | 3,933 | 1,974 | 1.992× | 119.162% |
| Main Linear + tails | 200,780 | 100,396 | 2.000× | 99.988% |
| Final Linear + tails | 786 | 528 | 1.489× | 61.151% |
| Scalar Softmax | 420 | 420 | 1.000× | 12.232% |

Pooling's greater-than-100% comparison retains the old P=1 scheduler as its
baseline; banked traversal/read overlap already explained this at P=2/4.
It is not superlinear scalar arithmetic. Final Linear's 2/2/1/1/1/1/1/1
assignment has a 62.5% load-balance ceiling before pipeline overhead.
Softmax is only 0.0713% of total P=8 cycles, so it is not the present model
throughput limiter.

Accepted input taps/features divided by `8 * stageCycles` are
99.950% / 79.776% / 99.545% / 79.433% / 49.978% / 30.303% for the six
parallel stages. Linear's scalar initiation interval is two clocks, so
Main Linear is near full scalar throughput; Final Linear reaches 60.606%
of that eight-core ceiling because of its uneven assignment. All other
parallel stage output counts are evenly divided.

Conv1 is exactly `225792/8 + 14` clocks. Conv2 is 2,049 clocks above its
conflict-free `3612672/8 + 14` boundary; the measured 2,048 fabric read-stall
clocks explain nearly all that excess. The remaining clock is not separately
attributed by the counters. Main/Final Linear retain the P>1 formula
`ceil(outputs/8) * (2*features + 2) + 12`. There are 115 model clocks outside
the seven stage intervals, versus 214 at P=4.

The comparison boundary includes test setup, input loading, stage execution
and output gathering, excluding UART transport and physical board execution.
Stage intervals include dispatch/fill and committed drain. Compare against
the measured P=4 baseline rather than assuming eightfold execution.

## 4. Memory traffic, arbitration and queues

| Stage | Physical activation reads | Conflicting transactions | Read backpressure clocks | Activation supply lane-waits |
| --- | ---: | ---: | ---: | ---: |
| Conv1 | 215,168 | 0 | 0 | 72 |
| Pool1 | 25,088 | 3,136 | 1 | 48 |
| Conv2 | 3,276,800 | 3,072 | 2,048 | 16,464 |
| Pool2 | 12,544 | 1,568 | 9 | 72 |
| Main Linear | 50,176 | 0 | 0 | 56 |
| Final Linear | 256 | 0 | 0 | 56 |
| Softmax | 30 | 0 | 0 | 5 |

Every stage has **zero fabric write-backpressure and final-chain result-stall
clocks**. Conv1/Conv2 retain 10,624/335,872 disabled padding operands, with no
physical RAM access. Their activation read totals are unchanged from P=4.
Source-bank bandwidth utilization is 95.25%/90.29% of eight reads/clock;
padding accounts for much of the unused capacity. Main Linear's physical
read utilization is only 6.25%, because one read broadcasts to eight lanes
and each scalar accepts every second clock; this is a bandwidth saving.

| Conv parameter traffic | Conv1 P=4 → P=8 | Conv2 P=4 → P=8 |
| --- | ---: | ---: |
| Physical weight reads | 56,448 → 28,224 | 903,168 → 460,800 |
| Physical bias reads | 6,272 → 3,136 | 3,136 → 1,600 |
| Avoided weight reads through broadcast | 169,344 → 197,568 | 2,709,504 → 3,151,872 |
| Parameter arbitration lane-waits | 0 → 0 | 0 → 0 |

Conv1's 784-position output-channel plane aligns with eight lanes. Conv2's
196-position plane does not: 32 window groups span two output channels.
They require two kernel-bank reads rather than one, accounting exactly for
the extra `32*288 = 9216` weight reads above the ideal 451,584 and 32 extra
bias reads. Both parameter banks progress independently; no parameter waits
are observed. Conv weight broadcast avoids 87.5%/87.245% of logical reads.

Those same Conv2 channel crossings reset spatial addresses by 196, which is
four modulo eight. Distinct addresses therefore collide in low-bit banks;
the observed 3,072 conflicts match 32 crossings × 32 input channels × three
middle-kernel-row taps. This is a measured activation scheduling limit, not
a numerical defect. Pool stride-two conflicts are mostly hidden by buffering
and scalar output cycles, so backpressure counts are not additive cycle losses.

Linear activation broadcasts reduce physical reads from 100,352/384 at P=4
to 50,176/256, avoiding 351,232/1,024 of the unchanged 401,408/1,280 logical
feature deliveries. Dedicated parameter banks are structurally conflict-free;
weight/bias read counts inferred from scalar acceptance are 401,408/128 for
Main Linear and 1,280/10 for Final Linear. These are inferred counts, not new
instrumented parameter measurements.

Read-conflict counters count accepted transactions containing conflicting
distinct addresses, not pairs of colliding lanes. Lane-wait counters are
overlapping lane-clock sums, not additive model-cycle losses. The parameter
counters instrument Conv only; zeros on Linear/Softmax do not establish no
parameter traffic. Existing model instrumentation does not record queue
occupancy/high-water marks; focused saturation checks and configured capacities
must not be substituted for whole-model occupancy measurements.

## 5. Routed implementation

Implementation ran only after structural and functional checks passed. The saved
P=4 flow is reused with Vivado 2026.1 build 6511674,
`xc7a200tfbv484-1`, six threads, default synth/opt/place/phys-opt/route, unchanged
board XDC and a 10 ns `sys_clk`. No bitstream or board programming is included.

The first synthesis attempt was killed by the guest kernel's OOM handler in
the existing 8 GiB Vivado VM, before a mapped resource/timing outcome existed.
The VM had no swap and no other active containers. That attempt is preserved
in `route-p8-memory-failed/`; it is a tool-runtime memory failure, not evidence
that the Artix-7 lacks resources or that the design fails timing. A retry uses
temporary 8 GiB guest swap, retaining all six Vivado threads and the identical
RTL/constraints/flow. Runtime diagnostics are saved in `runtime-memory-before.log`
and `runtime-swap-setup.log`; the temporary swap was removed after implementation
and checkpoint inspection (`runtime-swap-cleanup.log`, zero swap remaining).
The completed retry exited successfully; tool exit status does not imply timing
acceptance. Both checkpoints and the failed runtime attempt remain preserved.


The routed result is **22,407 LUTs / 10,423 FFs / 173 BRAM tiles / 144 DSPs**.
The device report gives 16.75% / 3.89% / 47.40% / 19.46% utilization respectively
(available: 133,800 LUTs, 267,600 FFs after reservations, 365 BRAM tiles, 740 DSPs).
Synthesis was 22,837 LUTs / 10,341 FFs, with the same BRAM/DSP counts.
Resource fit is not a blocker.

| Routed timing/coverage check | P=8 outcome |
| --- | --- |
| Setup WNS / TNS | **−1.764 / −2,494.949 ns**, 3,529 / 42,612 failing endpoints |
| Hold WHS / THS | +0.031 / 0 ns, zero failing endpoints |
| Pulse width WPWS / TPWS | +3.750 / 0 ns, zero failing endpoints |
| Route status | 39,112 / 39,112 routable nets fully routed, zero routing errors |
| Unconstrained internal endpoints / missing clocks / loops | 0 / 0 / 0 |
| Timing exceptions | None; active effective constraints match accepted P=4 exactly |

Evidence: route timing (`build/parallel-p8/route-p8/reports/route_timing.rpt`; historical path),
utilization (`build/parallel-p8/route-p8/reports/route_utilization.rpt`; historical path),
critical paths (`build/parallel-p8/route-p8/reports/critical_paths.rpt`; historical path),
`route_check_timing.rpt`, `route_status.rpt`, `effective.xdc` and
hardware-results.json (`build/parallel-p8/hardware-results.json`; historical path).
The production and read-only inspection scripts are `route.tcl` and
`inspect-route.tcl`; the routed checkpoint is `route-p8/post_route.dcp`.

All path names below are relative to `network/executor/banked/`:

| Source → destination | Slack | Data delay: logic + routing | Levels / largest data-net fanout |
| --- | ---: | ---: | ---: |
| `fabric/writeHead_reg[1]_replica/C` → `fabric/memoryA_bank_7/ram_reg/ADDRARDADDR[14]` | −1.764 ns | 1.448 + 9.817 ns | 8 / 31 |
| Same source → corresponding `memoryB_bank_7` address | −1.684 ns | 1.448 + 9.740 ns | 8 / 31 |
| `fabric/readUsed_0_reg/C` → `fabric/needed_0_7_reg/D` | −1.636 ns | 2.890 + 8.748 ns | 13 / 119 |
| `fabric/writeHead_reg[1]_replica/C` → `stage_1/packet_address_3_reg[10]/CE` | −1.603 ns | 1.696 + 9.668 ns | 10 / 191 |

The worst path is the queued-write selection dependency in
[BankedActivationMemory.scala](../../src/main/scala/memory/BankedActivationMemory.scala):158–178, 220–221:
select the head packet and remaining mask, decode candidate banks, priority-encode
a lane, dynamically select that lane's address, then drive BRAM row addressing.
The same selection also computes physical writes, head retirement and same-cycle
write-queue readiness, reaching the stage's held-packet enable
([BankedExecutionStage.scala](../../src/main/scala/generator/BankedExecutionStage.scala)).
The read path at lines 91–136 checks reserved slots, chooses the oldest request,
compares full addresses for broadcasts, then clears `needed` when issued.
These are fabric control/routing limits; the former dispatcher response-ready
reduction removed in the P=4 milestone has not returned.

Routing accounts for **87.1%** of the worst path and 75.2% of the reported read
path. This is not explained by a single extreme-fanout net: the worst write path
has fanout at most 31, while the readUsed launch has 119. The separate
high-fanout report (`build/parallel-p8/route-p8/reports/high_fanout.rpt`; historical path)
finds Conv parameter-control nets at 547/525 loads, dispatcher control at 361/337,
fabric state controls at 251/248 and queued address bits at 184. Those are risks,
not proof that each is on the worst path.

Placement's estimated congestion regions grow from accepted P=4's largest
4×4 global / 4×4 short regions to P=8's East 16×16 global and South 16×16 short
regions (`route-p8/console.log`, placement congestion table). However,
checkpoint congestion analysis (`build/parallel-p8/route-p8/reports/congestion.rpt`; historical path)
reports **no placement or initial-router windows above level 5**. The evidence
supports increased local routing pressure and long control routes, not global
unroutability or severe device-wide congestion.

Default DRC has warnings but no errors; methodology adds `TIMING-16` large-setup
violations to existing RAM/I/O warning classes. RAM collision warnings are
consistent with the source ownership assertion forbidding simultaneous read and
write of a bank. They are not a waiver or a substitute for the protocol tests.
CDC reports no crossing entries for the single-clock design; no bus-skew
constraint exists. Missing RESET/UART input/output delays and configuration-voltage
warnings remain as in the baseline. Board transport and external I/O signoff are
not established here. See `drc.rpt`, `methodology.rpt`, `cdc.rpt`,
`clock_interaction.rpt` and `exceptions.rpt` in the same report directory.

## 6. Differences from P=4 and the scaling projections

The direct hardware baseline is the accepted shared-control P=4 route:
8,181 LUTs, 5,593 FFs, 164 BRAM tiles, 72 DSPs and WNS +0.151 ns. The earlier
scaling audit used 8,208/5,597/+0.120 ns; both have identical model cycles and
logical capacity. All comparisons below use the accepted shared-control route.

| Metric | P=4 | P=8 | Change |
| --- | ---: | ---: | ---: |
| Complete-model cycles | 1,173,628 | 589,249 | −49.79% |
| Routed LUTs | 8,181 | 22,407 | +14,226; 2.739× |
| Routed FFs | 5,593 | 10,423 | +4,830; 1.864× |
| BRAM tiles | 164 | 173 | +9; 1.055× |
| DSPs | 72 | 144 | +72; 2× |
| Routed WNS | +0.151 ns | −1.764 ns | −1.915 ns |

The audit projected ~587,300 cycles, 17,204–19,979 LUTs, 8,501–11,194 FFs,
~176 BRAM tiles and ~144 DSPs. Measured cycles are 0.332% above that illustrative
projection; LUTs are 12.15% above its upper estimate. FF/BRAM/DSP estimates were
reasonable. Execution efficiency does not imply area efficiency or timing closure.

| Routed hierarchical subtotal | P=4 LUT / FF | P=8 LUT / FF |
| --- | ---: | ---: |
| Activation fabric, including banks | 2,367 / 849 | 8,908 / 1,707 |
| Conv1 parameter delivery, including ROM control | 462 / 100 | 1,999 / 200 |
| Conv2 parameter delivery, including ROM control | 476 / 120 | 2,552 / 248 |
| Entire Main Linear stage | 703 / 587 | 1,199 / 1,061 |
| Entire Final Linear stage | 484 / 417 | 1,017 / 789 |

Fabric LUTs grow **3.763×**; it now occupies 39.8% of all LUTs. Fabric and the
two distinct Conv delivery subtrees account for about **71.4% of the total LUT
increase**. Their address/candidate/broadcast networks grow faster than simple
scalar replication. This is measured hierarchy attribution, not exact pricing
of individual arbitration expressions. These rows are separate subtrees;
parameter delivery remains nested within its Conv stage, so do not also add
whole Conv stage costs. Cross-hierarchy LUT combining limits exact additive
accounting. Full attribution is in
full_hierarchy.rpt (`build/parallel-p8/route-p8/reports/full_hierarchy.rpt`; historical path)
and the matching P=4 `route_hierarchy.rpt`.

Physical memory is **152 RAMB36 + 42 RAMB18 = 173 tiles**:

| Owner | P=4 tiles | P=8 tiles |
| --- | ---: | ---: |
| Activation banks | 16 | 16 |
| Conv1 weight/bias partitions | 4 | 8 |
| Conv2 weight/bias partitions | 10 | 12 |
| Main Linear weight/bias partitions | 130 | 132 |
| Final Linear weight/bias partitions | 4 | 5 |

Main Linear weights remain 128 RAMB36s; increased parallel partitioning does not
replicate that full ROM. Final Linear has eight weight RAMB18s, but only two
bias RAMB18s: six single-neuron bias partitions fold away in synthesis, explaining
three fewer tiles than the audit's simple 176-tile estimate. Logical partitions
still reconstruct all biases. All 16 activation banks map to one RAMB36 each,
retaining 68.06% logical-bit utilization of allocated tiles. Parameter storage is
58.38% of its 157 allocated tiles by raw logical bits, versus 61.93% at P=4.
This measures capacity/fragmentation, not access utilization; no memory packing
or parameter redesign was attempted.

## 7. Production acceptance at 100 MHz

**Functionally supported; not accepted for production at 100 MHz.** P=8 elaborates
unchanged, passes all 178 distinct cases including every saved MNIST node/model
comparison, and fits and fully routes on the target. It fails internal setup
timing by 1.764 ns with 3,529 failing endpoints. Hold and pulse width pass, with
zero unconstrained internal endpoints. This is a **routed-timing failure**, not
an elaboration/correctness/deadlock/resource-capacity failure. The observed bank
conflicts reduce performance slightly but do not block correct execution.

acceptance.json (`build/parallel-p8/acceptance.json`; historical path) records the separate gates.
No clock relaxation, timing exceptions, RTL optimization or major pipeline
change was made. No bitstream or board programming was performed. The unchanged
board constraints leave RESET/UART I/O delays unspecified; internal timing
acceptance would not by itself establish external interface or board signoff.

## 8. Next milestone and P=16 risks

Keep accepted P=4 as the 100 MHz implementation. Before attempting P=16,
run a bounded P=8 fabric-control timing milestone, using this checkpoint:

1. First evaluate replacing binary lane selection and the second dynamic
   address/data selection on the write head with a factored one-hot priority
   selection. This directly targets the measured worst path and duplicated
   bank routing while preserving oldest-head priority and physical commit.
   It is a candidate, not a demonstrated fix.
2. Inspect the read slot/bank broadcast-comparison and `needed` update cone
   next. Factor repeated bank/address selection only where synthesized evidence
   supports it; preserve same-cycle retire/refill and reserved-response ordering.
3. Only if local restructuring is insufficient, evaluate a registered per-bank
   issue boundary with explicit credits and commit tracking. That changes
   latency/protocol timing and needs a separately justified design and full
   regression. Do not insert it merely to hide the present timing failure.

Parameter-control fanout and the large Conv delivery LUT subtrees are secondary
follow-ups after the measured fabric paths, rather than reasons to redesign
scalar arithmetic. A future change must retain exact lower-P cycles/traffic or
explain and justify every difference against the preserved evidence.

P=16 also increases bank/broadcast selection networks and small-ROM fragmentation;
Final Linear's ten outputs cannot fill sixteen cores, and Conv2's 196-position
planes remain unaligned. Whole-model queue high-water marks and physical board
behavior are still unmeasured. No P=16 implementation was started. Functional
parameterization and resource headroom do not establish its timing feasibility.
