# Buffered Conv snapshot read pipelining

Phase 1 changes only local snapshot preparation. Row refill → snapshot →
replay/MAC → next window remains strictly serialized. There is one snapshot,
with no next-window overlap, spatial parallelism or lane/parameter changes.

## Read protocol and change

`BufferedConvControl` first populates tagged kernel-height row slots. External
refill requests advance only on `io.read.fire`; a four-entry metadata FIFO
associates variable-latency banked responses with refill words/masks. Requests
remain stable under stalls. That interface is unchanged.

Inside `ConvWindowStorage`, each slot/column bank is a `SyncReadMem`. An enabled
local read is unconditionally accepted on the next rising edge; data is available
in the following cycle. `RegNext(select, false.B)` aligns the one-hot response
selection with that read. There is no local ready signal, response backpressure
or extra output register. Consecutive reads are supported, including changes of
slot/bank. Refill and snapshot phases never access the cache concurrently.

Previously `snapshotRequest` issued an in-bounds read, then `snapshotResponse`
captured its result; only capture advanced `index`, `ic`, `ky`, `kx`. A padded
tap instead wrote zero and advanced directly in `snapshotRequest`. Thus nine
in-bounds taps occupied eighteen clocks. Tap order is input channel, kernel row,
kernel column; output position is row-major. Replay starts after the last write
and holds its tap/group/operand until all active lanes accept it.

Now `snapshotRequest` issues one tap every clock. A one-stage metadata pipeline
retains its index, in-bounds flag and resettable valid bit. In-bounds taps enable
the existing RAM read; padded taps disable RAM and capture zero through the same
pipeline. This avoids invalid physical reads and simultaneous competing writes
when padding follows a real read. The accepted-request index advances only on
this unconditional local issue, independently of external refill stalls.

| Snapshot clock | Issue | Capture |
| --- | --- | --- |
| 1 | Tap 0 | — |
| 2–9 | Taps 1–8 | Taps 0–7 |
| 10 | — (`snapshotDrain`) | Tap 8 |
| 11 | Replay can accept tap 0 | — |

The final request enters `snapshotDrain`; only capture of the final indexed
response enters replay. Reset gates requests and writes and clears pending valid,
FSM and traversal state. The unreset data/index registers cannot authorize a
write or replay. A restart refills rows and overwrites the complete snapshot.
There is no outstanding local response beyond one clock. External cancellation
continues to follow the existing stage/fabric reset contract.

For T taps of which R are real, preparation changes from T+R to T+1 clocks.
All-padding windows therefore cost one extra clock; singleton real reductions
are unchanged. The optimization is generic across supported geometry, padding,
stride and input channels rather than specialized for the benchmark.

## Modified files

- `src/main/scala/control/BufferedConvControl.scala`: issue/capture pipeline and
  final-response drain barrier.
- `src/test/scala/generator/ParallelConvSpec.scala`: focused cycle, alignment,
  replay-stall and reset/restart test, alongside existing numerical/protocol tests.
- This report. Storage and stage wiring need no changes.

## Validation and measurement

Measurements use the existing `simple_mnist_int8` saved integer vector 0,
strict provenance, unchanged model/parameters/references, Verilator, default
precision (requantize 32, Softmax 24), chaining/view elimination enabled,
verification enabled and scalar activation banks (`dualPortActivation=false`).
Profiling is explicitly enabled for stage measurements. No training/reference
generation, CI sweep, Vivado run or device programming is part of this work.

Commands from repository root:

```bash
sbt compile
sbt -Dsimulator=verilator -Dnn2hl.verify=true 'testOnly model.ParallelConvSpec'
sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 -Dtests=1 \
  -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true \
  -Dnn2hl.dualPortActivation=false 'testOnly top.ModelTopTest'
```

Repeat the model command at P=2/8/16/32 and P=1; disable profiling for controls.
Raw logs and the before-change RTL are retained outside source under
`/private/tmp/nn2hl-snapshot-phase1/`.

Production `sbt compile` passed. `model.ParallelConvSpec` passed all **48**
cases (11m33s), including the new ten-clock snapshot schedule, reset during
preparation, reset on final capture and reset on the first replay clock. Two
complete controller restarts use different signed data, with held replay packets
and partial channel groups. Existing cases check independent convolution sums,
INT32 wrapping and fused tails, padding/boundaries, large/singleton kernels,
stride, channel spacing, C_out<P, delayed/stalled refills, stable held writes,
repeated inference and complete draining. No assertion or timeout was weakened.
The telemetry test passed all four verification/profiling combinations.

An initial isolated focused run recorded a passing test in XML but its sbt
reporter lost its socket and hung; it was interrupted. The subsequent complete
48-case run exited successfully with no reporting errors. This infrastructure
failure was not counted as an additional clean validation run.

Selected SHA256 identities (unchanged saved data):

```text
model.json  c35abb8748b77b4d421d7481059a398e3e5aa2d1ed916b12461fb8b1eb76a640
ONNX        39b527c3411435efbaa9d1493c13708159609efd022d5e906240eff8e6c0d40b
manifest    89ebd431b80f6c5bef439dd35111a52eeb856e8bbfe57a08582eecc4223f8314
input_000   da29c00054885137a2243f26bc802256c503bff125721d114994644a0d8dfecf
output_000  0da60d57edb333e250721a30252e33db695c576fa7487a9ca0ac78b848612786
```

## Saved-model benchmark comparison

All five before-change runs reproduced the supplied October 29 baseline exactly.
All five after-change runs passed strict saved-vector comparison. Each row saves
5,408 cycles in both Conv and total execution; percentage reduction is relative
to its own before value.

| P | Conv before | Conv after | Total before | Total after | Cycles saved (each) | Conv reduction | Total reduction |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 2 | 37,068 | 31,660 | 91,172 | 85,764 | 5,408 | 14.59% | 5.93% |
| 4 | 24,706 | 19,298 | 57,174 | 51,766 | 5,408 | 21.89% | 9.46% |
| 8 | 18,542 | 13,134 | 40,192 | 34,784 | 5,408 | 29.17% | 13.46% |
| 16 | 18,486 | 13,078 | 29,318 | 23,910 | 5,408 | 29.25% | 18.45% |
| 32 | 18,454 | 13,046 | 29,286 | 23,878 | 5,408 | 29.31% | 18.47% |

The **measured 5,408-cycle reduction agrees exactly with the theoretical
676 × (18 − 10) estimate** at every tested buffered parallelism. Linear stage
cycles are unchanged (54,102 / 32,466 / 21,648 / 10,830 / 10,830 respectively).
Total execution remains Conv + Linear + two transition clocks. These are hardware
execution cycles; input loading and final output transfer are outside the counter.

| P | Conv external value reads before → after | All-stage value reads before → after | Read stalls before → after | Write stalls before → after | Row-refill packets before → after |
| --- | ---: | ---: | ---: | ---: | ---: |
| 2 | 784 → 784 | 27,824 → 27,824 | 0 → 0 | 0 → 0 | 392 → 392 |
| 4 | 784 → 784 | 17,008 → 17,008 | 0 → 0 | 0 → 0 | 196 → 196 |
| 8 | 784 → 784 | 11,600 → 11,600 | 0 → 0 | 0 → 0 | 112 → 112 |
| 16 | 784 → 784 | 6,192 → 6,192 | 0 → 0 | 0 → 0 | 56 → 56 |
| 32 | 784 → 784 | 6,192 → 6,192 | 0 → 0 | 0 → 0 | 28 → 28 |

Reads and stalls above are measured stage profiler counters; both stages report
zero read/write stalls and zero activation conflicts in every matrix run.
Refill packet counts are source-derived from 28 rows × ceil(28/P), distinguished
from enabled scalar-value reads. The unchanged cache organization/schedule loads
each of the 784 input pixels once. Local cache reads and snapshot writes remain
676 × 9 = 6,084 each, derived from the schedule, not new hardware counters.
No row-cache traffic is added; only spacing between local requests changes.

P=1 passed the exact saved reference at **156,862 execution cycles**, matching
the existing baseline. Its scalar path is unchanged. The first P=1 attempt failed
before simulation because ccache reused a precompiled header referencing another
simulator directory. Failure artifacts were moved to `p1-failed-native/` in the
log root before retry. `CCACHE_SLOPPINESS=` (strict checks, as documented in the
testing guide) produced a clean passing retry; no hardware/test behavior changed.
Profiling-disabled controls use the same strict cache policy.

Profiling controls passed exact saved outputs with identical execution and
transaction counts:

| P | Profiling on execution | Profiling off execution |
| --- | ---: | ---: |
| 4 | 51,766 | 51,766 |
| 16 | 23,910 | 23,910 |

The profiling-disabled generated RTL contains no stage/parameter/delivery
measurement print markers or buffered traffic ports. The 48-case suite also
checks absence of measurement logic before FIRRTL optimization in all four
verification/profiling combinations. No instrumentation was added by this patch;
the ordinary inference-cycle counter remains available. In total, 13 clean
saved-model cases passed (five before, five after, P=1, two profiling controls).
No full Scala CI regression, unrelated operator sweep or physical build was run.

## Correctness risks and mitigations

| Risk | Mitigation and evidence |
| --- | --- |
| Read data paired with the next tap | Index captured on the same edge as the RAM request; consecutive signed taps checked directly and through independent convolution sums |
| Padding overwrites a real response | Padding uses the same delayed single-write path, with RAM disabled; mixed and all-padding geometries pass |
| Final tap read before its write | Final-response drain state; replay becomes visible only after the snapshot write edge; explicit cycle assertion |
| Stalled refills skip words | Original `fire` counters and FIFO metadata remain unchanged; delayed-response/stalled-request tests pass |
| Replay changes a held operand | Snapshot is written only during preparation/capture; original all-active-lane advance remains unchanged; held replay and held result tests pass |
| Old response survives reset | Resettable pending valid, reset-gated issue/write, complete fresh snapshot before replay; partial/final/just-completed reset tests pass |
| Channel masks/order or completion regress | Existing uneven-group, C_out<P, repeated inference, last/write-drain checks and exact saved-model comparisons |

## Remaining bottlenecks and limits

Preparation still occupies T+1 clocks per window and is completely exposed;
there is no preparation/replay overlap. Row checks/refills, channel-group replay,
MAC acceptance, output queues and physical write commits remain in the schedule.
At P>8 this model still has only eight participating Conv lanes; no spatial or
reduction parallelism was added. Linear is unaffected and dominates many totals.

All-padding windows incur the documented one-clock pipeline drain overhead.
The performance results concern the saved unpadded workload, not every supported
geometry. Simulation cycles do not establish FPGA frequency, resource use,
physical throughput or higher-P board support. No synthesis or routed timing
measurements were run.

## Generated hardware review

Compared matching profiled P=32 `ModelTop.sv` before/after, removing comments
and normalizing whitespace: **94 module definitions in both**, identical module
names, and **only `BufferedConvControl` changed**. All other definitions,
including `ConvWindowStorage`, activation storage, stage wiring, parameter ROMs,
MACs and measurement logic, match. The emitted memory-array count stays 165.
The controller adds six functional register bits for nine taps: four index bits,
one pending-valid bit and one in-bounds flag (excluding simulation randomization
registers). In general the metadata is `max(1, ceil(log2(T))) + 2` bits.

The eight-state FSM is retained, replacing alternating response state behavior
with a final drain. Existing dynamic snapshot write decode and replay mux are
unchanged; the write index now comes from the delayed metadata register. No new
array, memory copy, read port, division/modulo or combinational request-to-response
path is introduced. Consecutive synchronous reads reuse the same RAM port.
This is emitted-structure evidence, not a synthesized utilization or timing result.
