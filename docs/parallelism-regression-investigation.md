# Parallel execution regression investigation

Investigation date: 2026-10-29. Baseline: `b508d0735c0f2f6e99a7cb3b538643ab9d5f8574`.
Regressed: `8b470b039754dc7e07bda4b3138b0cfacdd7218f`.
Scope: saved `simple_mnist_int8` integer vector 000, RTL simulation execution clocks.

## 1. Executive summary

**Confirmed cause:** the banked Conv stage now selects `BufferedConvStage`, replacing independently scheduled output windows with shared, sequential window snapshot and output-channel replay. At P=4, exact-commit simulations reproduce 44,963 → 57,174 execution clocks. The entire 12,211-clock increase is in the fused Conv stage; Linear is unchanged. Selecting the retained direct stage in an otherwise unchanged disposable regressed checkout restores 44,963 clocks and exact outputs.

The cache reduces external activation reads substantially, but its preparation does not overlap arithmetic. Every nine-tap window takes 18 clocks to snapshot before replay begins. Across 26×26 positions that is **12,168 serialized clocks**, independent of P. In addition, the new mapping can use at most eight Conv lanes for this eight-channel model. Increasing P beyond eight no longer parallelizes spatial positions. Linear also has only ten independently assigned outputs, so P=16 and P=32 have the same number of reduction passes.

This is an architectural throughput trade-off, not evidence that banking became slower. It preserves exact arithmetic and lowers activation traffic. The smallest correction to investigate is pipelining snapshot reads, followed by overlapping preparation with replay and distributing spatial work when channels cannot occupy P lanes. Neither correction is implemented here. FPGA area and timing need separate validation before adopting a faster schedule.

## 2. Commit history and source diff

Executed the requested `merge-base`, range log, diff stat and complete `src/main/scala/` diff. The merge base is the baseline itself: **baseline is an ancestor**. The range nevertheless contains two merged development histories, so its log is not a single linear sequence of hardware changes.

First-parent history from the baseline:

```text
b508d07 baseline
914720a Change in standard config and test was run
b7e1bfb CI test memory optimization
3acc5f0 Merge branch 'main' into Verilator-Optimization
d06ea77 Fixed merge conflict
8b470b0 Optimized test coverage
```

The second parent of `3acc5f0` is `befeb7f`, carrying the hardware branch:
`7c81893` (dual-port option), `859adc9` (routing/reset gating),
`d5c3338` (buffered Conv and dispatcher queue), `e79a4e4` (channel solution),
then `befeb7f` (merge with main). `d5c3338` temporarily changed Linear as well;
`e79a4e4` restored those changes. **There is no endpoint diff in Linear,
LinearParameterBanks, ParameterFeeders, SchedulingPlan, ModelExecutor,
ConvLaneTraversal, scalar operators or model loading.** Attributing the endpoint
regression to the intermediate Linear rewrite would be incorrect.

The endpoint diff spans 54 files, 3,605 insertions and 237 deletions. Only 11
production files change under `src/main/` (581 insertions, 64 deletions), including
the Verilog RAM resource. The full changed-hardware inventory is below.
`d06ea77` fixes the wrapper's diagnostic gates from `Verification.enabled` to
`Profiling.enabled`; `8b470b0` has no production hardware changes. On the tested
first-parent branch, the new schedule arrives at `3acc5f0`; this is source-history
attribution, not a measured bisect of all intermediate commits.

CI cleanup, test consolidation, documentation and native compilation settings
are separate changes. In particular, `VERILATOR_JOBS` changes 2 → 1 and the
forked JVM/resource/build settings affect host compilation, not inference clocks.

## 3. Benchmark equivalence

Artifacts and vectors are ignored local data, not historical Git objects.
Historical benchmark artifact identity therefore cannot be recovered from the
two commit IDs alone. For this investigation, copied the **same existing saved
cohort** into both exact-commit archives. No training, parameter changes or
reference generation occurred. Strict provenance passed with six expanded nodes,
20 hashed files and no missing guarantees; model tests also run strict preflight.

| Property | Both controlled revisions |
| --- | --- |
| Source graph | Conv, Flatten, Linear: three JSON nodes |
| Expanded graph | Conv, ReLU, Requantize, Flatten, Linear, Requantize: six nodes |
| Planned execution | Two stages: Conv→ReLU→Requantize and Linear→Requantize; view eliminated |
| Input | INT8, batch 1, 1×28×28 = 784 elements |
| Conv | Eight 3×3 filters, stride 1, no padding, 72 weights, eight biases |
| Conv output / Linear input | 8×26×26 = 5,408 elements |
| Linear | 5,408 features × ten outputs; 54,080 weights, ten biases |
| Final output | Ten INT8 elements |
| Numeric widths | Activation/weight 8; bias/accumulator 32 |
| Fractional bits | Requantize 32, Softmax 24; no Softmax in this graph |
| Elaboration | Chaining and view elimination enabled; verification true |
| Memory | Capacity 6,272, stored width 8, two buffers; four fabric transaction slots |
| Banking | P scalar banks per buffer; new optional dual-port mode explicitly false |
| Simulation | Verilator 5.044, Scala 2.13.14, Chisel 3.6.1, ChiselTest 0.6.2; sbt 1.12.15, Java 17.0.18 |

Selected SHA256 identities (identical across disposable checkouts):

```text
model.json   c35abb8748b77b4d421d7481059a398e3e5aa2d1ed916b12461fb8b1eb76a640
ONNX         39b527c3411435efbaa9d1493c13708159609efd022d5e906240eff8e6c0d40b
conv_weight  0b8ed7bd16ae5a2a22d620d8a472ce87590edf1513e1779dccaea01b5e55e888
conv_bias    04a4726e06932ec7b72f21df3e44ea328f58e10e02ad43ecd8f5f2e457beaae2
fc_weight    0856c06f8da22f94e200977f5280bdd6151f64a74fd47d36b3187c77cc5d62a2
fc_bias      73ffda127ccccf05b403f1f2e93a474a01bac294ff6a8e253ecf89326e036a3d
reference    89ebd431b80f6c5bef439dd35111a52eeb856e8bbfe57a08582eecc4223f8314
input_000    da29c00054885137a2243f26bc802256c503bff125721d114994644a0d8dfecf
output_000   0da60d57edb333e250721a30252e33db695c576fa7487a9ca0ac78b848612786
```

`top.ModelTopTest`, `top.ModelTop` and the execution-counter interval have no
endpoint changes. The start edge zeroes the counter; subsequent execution edges,
including completion, increment it. It freezes at final stage physical completion,
before final output gathering. Input loading, output serialization and initial
test setup affect transaction clocks, not these execution totals. Every completed
model comparison requires exact values, lengths, masks and final marker.

## 4. Changed hardware architecture

Paths below are relative to `src/main/scala/` unless explicitly marked.

| Changed file / boundary | Previous → new behavior | Scheduling impact and purpose |
| --- | --- | --- |
| `generator/BankedStageScheduler.scala` | Original class renamed `DirectBankedStageScheduler`; wrapper selects `BufferedConvStage` for P>1 Conv | Changes work ownership from complete flattened outputs l,l+P,… (including spatial parallelism) to output channels l,l+P,… at one common position. Main cause; P=1 never enters this path. Intentional architecture, not required by integer correctness. |
| `control/BufferedConvControl.scala` (new) | Independent lane traversal → tagged row refill, snapshotRequest/snapshotResponse, replay FSM | Refill, snapshot and replay are mutually exclusive. One synchronous tap read takes two states; all taps must be captured before MAC input becomes valid. Adds latency and serial work for P>1; tags and acceptance-based advancement preserve correctness of cached rows, stride and padding. Serialization itself is not a correctness requirement. |
| `memory/ConvWindowStorage.scala` (new) | No local row cache/snapshot → kernel-height row slots, P column banks, register snapshot | Local synchronous scalar tap reads; P-wide refills do not imply P-wide snapshot reads. Saves external reads; introduces local storage. No evidence here of physical primitive packing. |
| `generator/BufferedConvStage.scala` (new) | Independently supplied lane operands → one operand broadcast to active output-channel lanes, each with accepted bit | Snapshot advances only when all active recipients accepted. Dedicated channel parameter ROMs replace Conv parameter arbitration; lane result queues retain addressed writes. Coupling is needed for this broadcast's stability; insufficient channels leave lanes unused. |
| `generator/BankedReadDispatcher.scala` | Replaceable single packet register → two-entry Queue with pipe=false, flow=false | Cuts fabric-ready→reservation combinational path. Can enqueue/dequeue each cycle when not full; full queue cannot refill on its first dequeue edge. Possible extra bubbles under pressure, not an obligatory extra cycle per request. Used by direct/Linear stages, bypassed by buffered Conv refill. P>1 only. |
| `generator/BankedModelExecutor.scala` | Constructor/property adds optional dual-port activation selection, metrics adapted | Stage FSM, configure, physical commit barrier, source/destination ownership and final gather remain unchanged. No serialized extra stage or tensor transfer added. Default false preserves baseline fabric layout. |
| `memory/BankedActivationMemory.scala` | P scalar arrays per buffer retained by default; optional P/2 two-port shared arrays | Optional port mapping fixes each lane half to one port; each port arbitrates oldest slot and broadcasts duplicate addresses within its group. Does not create two fully flexible ports for every requester. Default-false path retains original arbitration/latency/commit behavior. Required collision and response semantics remain. |
| `memory/DualPortRAM.scala`, `memory/RamTdpWf.scala`, `src/main/resources/RamTdpWf.v` (new) | Optional common-clock true dual-port template and wrapper | Two enabled synchronous ports share storage without tensor replication. Callers exclude cross-port write and mixed collisions. Not instantiated by the controlled default benchmarks. P>1 optional resource trade-off, not causal here. |
| `generator/ConvParameterBanks.scala` | Reset masking moves after candidate arbitration; matches use selected candidate; ROM enables use fire | Keeps arbitration history frozen and prevents acceptance during reset while shortening reset's combinational reach. Outside reset, selection/acceptance behavior equivalent. Retained direct Conv path; buffered Conv uses dedicated ROMs. Does not explain steady-state regression. |

ReLU/requantize arithmetic, their stream transport, Linear ROM partitioning and
reduction control are unchanged. Both endpoints retain per-lane depth-two result
queues and completion only after physical writes and outstanding reads drain.
The new buffered schedule has its own accepted-bit and final packed-count checks;
these must survive any correction.

## 5. Stage-level cycle comparison

Direct measurements, profiling enabled, one saved vector per configuration:

| P | Baseline Conv stage | New Conv stage | Baseline Linear | New Linear | Baseline total | New total | Extra clocks |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 2 | 24,350 | 37,068 | 54,102 | 54,102 | 78,454 | 91,172 | 12,718 |
| 4 | 12,495 | 24,706 | 32,466 | 32,466 | 44,963 | 57,174 | 12,211 |
| 8 | 6,411 | 18,542 | 21,648 | 21,648 | 28,061 | 40,192 | 12,131 |
| 16 | 3,389 | 18,486 | 10,830 | 10,830 | 14,221 | 29,318 | 15,097 |
| 32 | 1,813 | 18,454 | 10,830 | 10,830 | 12,645 | 29,286 | 16,641 |

In every completed configuration, total = Conv stage + Linear stage + **two
clocks**. These account for launch/transition intervals outside the profiler's
active-stage windows. Their delta is zero. Thus all additional elapsed clocks
reconcile to the Conv stage, without assigning any to Linear or final gathering.
The supplied P=1 total is unchanged at 156,862; its scalar executor and arithmetic
have no endpoint diff. P=1 is not part of the instrumented banked-stage table.

Profiling neutrality was checked separately at P=4 and P=16 on both endpoints:

| Revision | P=4 profiling off / on | P=16 profiling off / on |
| --- | --- | --- |
| Baseline | 44,963 / 44,963 | 14,221 / 14,221 |
| Regressed | 57,174 / 57,174 | 29,318 / 29,318 |

All four plain/profile pairs have identical execution totals and
exact reference outputs. No production diagnostic changes were needed.

| P | Baseline Conv physical reads / read stalls / conflict packets | New Conv | Linear physical reads, both |
| --- | --- | --- | ---: |
| 2 | 48,672 / 0 / 0 | 784 / 0 / 0 | 27,040 |
| 4 | 48,672 / 312 / 936 | 784 / 0 / 0 | 16,224 |
| 8 | 48,672 / 312 / 1,404 | 784 / 0 / 0 | 10,816 |
| 16 | 48,672 / 332 / 1,638 | 784 / 0 / 0 | 5,408 |
| 32 | 48,672 / 277 / 1,521 | 784 / 0 / 0 | 5,408 |

A conflict packet counter is not a count of lost clocks. Duplicate Linear
requests broadcast from one activation read, so logical reads remain 54,080
while physical reads decrease with fewer reduction passes.

Stages include arithmetic, fused elementwise tails, memory service and final
commit. Existing profiling cannot assign separate clock totals to concurrent
ReLU/requantize tails. `StageMeasurements` is byte-identical between endpoints;
its cycle counter includes the finish event and excludes launch. The always-on
inference counter is the authority for totals. Delivery wait totals are **lane
events**, not elapsed clocks; they must not be added to execution time.

## 6. Bottlenecks and supporting evidence

The source-exact count of serialized snapshot states is:

```text
676 positions × 9 taps × (request + response) = 12,168 clocks
replay inputs = 676 × 9 × ceil(8/P) clocks at ideal one accepted tap/clock
             = 24,336 (P=2), 12,168 (P=4), 6,084 (P>=8)
```

The 12,168 clocks are a structural count, not an independently sampled FSM
counter. They explain the nearly constant low-P offset. Remaining differences
include changed old-path conflicts, refill/row-check costs and drain behavior;
net regression need not equal snapshot cost exactly.

At P=4, baseline Conv consumes 48,672 physical activation reads with 312 read
stall cycles and 936 conflicting accepted packets; buffered Conv uses 784 reads,
zero read stalls and zero conflicting packets. Both have zero write stalls and
zero result-lane waits. Activation-lane wait events increase 1,288 → 50,120:
the cores wait for local preparation rather than contended external RAM.
Parameter physical reads increase 12,168 → 48,672 while broadcasts decrease
36,504 → 0, because the old spatial lanes could share a channel/tap ROM read;
new channel lanes need distinct weights. Both report zero parameter lane waits.
Thus additional parameter transactions are not evidence of serialized parameter
service: they use separate banks and coincide with accepted MAC operands.

**Confirmed cause:** lost spatial parallelism. At P=16, only eight Conv lanes
can accept inputs and at P=32 only eight can do so. Their maximum participation
is 50%/25% even during replay, with no MAC work during snapshots/refills.
Only ten Linear lanes can own outputs at either P. Extra lanes do not split the
5,408-feature reduction; there is no reduction-tree acceleration from P=16→32.

The unchanged Conv output layout is channel-spaced: 676 logical elements per
channel with a physical stride of 784 (`control/ReadLayout.scala`). New
simultaneous channel outputs therefore collide on one scalar bank at P=16
(784 mod 16 = 0), whereas P=32 splits them between two banks (784 mod 32 = 16).
The write queue can hide most physical serialization; zero write-request stalls
does **not** mean every packet commits in one clock. This affects the final tail
as well as bank utilization. Row refills need 56 accepted packets at P=16 versus
28 at P=32. The source predicts 28 fewer refill clocks and four fewer terminal
write clocks at P=32; this is a source-derived explanation to compare against
the measured **32-clock** stage difference, rather than a sampled pending-commit
trace. Linear takes 10,830 clocks at both P=16 and P=32; its throughput does not
improve once every output owns a lane.

No new external memory rereads explain the increase: the cache reads each of the
784 input values once. No final drain interval can explain it because that lies
outside `inferenceCycles`. More restrictive all-lane acceptance can couple lanes
under uneven downstream stalls, but zero result waits here provide no evidence
that this is a separate material bottleneck for the saved vector.

## 7. Causal attribution

Two one-condition disposable experiments retain all other regressed sources,
including the two-entry dispatcher and reset-gating changes. In
`generator/BankedStageScheduler.scala`, replace only the wrapper's
`if (parallelism > 1 && plan.head.node.isInstanceOf[ConvNode])` with `if (false)`.
This selects the retained direct stage without reverting memory safety or RAM
support.

| Disposable configuration | P=4 total | P=16 total | Exact saved output |
| --- | ---: | ---: | --- |
| Baseline, unmodified | 44,963 | 14,221 | Pass |
| Regressed, unmodified | 57,174 | 29,318 | Pass |
| Regressed, direct-stage selector only | 44,963 | 14,221 | Pass |
| Direct stage + baseline dispatcher | 44,963 | 14,221 | Pass |

**Confirmed cause:** the selector/scheduler change accounts for 100% of the
observed net regression at the focused P=4 and P=16 configurations. Both stage
totals and transaction totals return exactly to baseline. The new dispatcher,
default-false memory option and reset gating together contribute zero net clocks
in these direct-stage controls. Independently replacing the dispatcher with its baseline source also changes
neither stage nor total at P=4/16. Thus its measured contribution is zero in
these controls; this does not prove every possible workload is unaffected.

A useful exact reconciliation separates structural work from measured residuals:

| P | Serialized snapshot clocks | Extra ideal replay clocks from lost spatial lanes | Change in remaining stage overhead | Measured total delta |
| --- | ---: | ---: | ---: | ---: |
| 2 | 12,168 | 0 | +550 | 12,718 |
| 4 | 12,168 | 0 | +43 | 12,211 |
| 8 | 12,168 | 0 | −37 | 12,131 |
| 16 | 12,168 | 3,042 | −113 | 15,097 |
| 32 | 12,168 | 4,563 | −90 | 16,641 |

Snapshot counts come directly from the FSM and all taps are in bounds. Ideal
replay compares `9*ceil(5408/P)` for independent direct windows with
`9*676*ceil(8/P)` for channel groups. Residual = measured stage time minus those
structural work counts. It includes row checks/refill, old-path contention,
startup and tail commits; it is **not** a directly measured queue-stall breakdown.
These terms reconcile the totals exactly without treating lane-event counters
as elapsed clocks.

**Strongly supported hypothesis:** overlapping next-window preparation with
current replay will remove most of the 12,168-clock preparation exposure when
replay provides enough slack. At P>=8, nine replay clocks cannot fully hide an
unmodified eighteen-clock snapshot; pipelining snapshot requests or increasing
local read bandwidth is necessary as well. This has not been implemented or simulated and
does not establish a particular FPGA frequency or resource saving.

**Unverified possibilities:** workload-dependent bubbles from the dispatcher's
registered full condition; broadcast coupling under externally imposed stalls;
different results with optional dual-port layout or disabled chaining. None is
needed to explain the controlled default regression. FIFO occupancy and
outstanding-request time histories were not sampled; fabric stall and physical
traffic counters are the measured evidence available here.

## 8. Recommended corrections, ranked

1. **Pipeline snapshot reads first, then overlap preparation with replay** in
   `BufferedConvControl.nextSnapshot` and its snapshotRequest/snapshotResponse FSM,
   plus `ConvWindowStorage` snapshot ownership.
   Issue synchronous cache reads each clock with matching response index/valid
   metadata rather than mandatory request/response alternation. Nine requests
   plus a final response would take about ten clocks instead of eighteen per
   window: approximately **5,408 clocks saved** across 676 windows, subject to
   startup/tail behavior. This is the smaller first experiment. Next, prepare the
   following position in another snapshot while current taps replay. Current
   exposed snapshot work is 12,168 clocks; hiding that exposure is an upper
   target for overlap, not an additive or measured speedup. This retains cached refills, channel
   ROM partitioning and physical write commits. Risks: overwriting live operands,
   evicting rows still in use, response/index misalignment, padding and stalled
   payload changes. A second nine-value INT8 snapshot is small for this model,
   but generic large reductions and read selection paths require area/timing
   review. Verify `ParallelConvSpec`, cache/traversal cases, delayed responses,
   reset during refill/replay, uneven groups, kernel>input, stride/padding, and
   exact saved-model comparisons before performance acceptance.

2. **Use idle lanes for spatial positions when output channels are fewer than P**
   in `BankedStageScheduler` selection, `BufferedConvStage` lane mapping and
   `BufferedConvControl`. This addresses the additional high-P scaling loss that
   overlap alone cannot fix. Prefer a generic shape-based policy or bounded
   spatial groups; do not special-case MNIST. Ideal replay savings alone are
   3,042 clocks at P=16 and 4,563 at P=32; new arbitration and storage access
   can reduce that benefit. The retained direct path is a
   useful experimental control and potential limited fallback. Restoring it
   wholesale loses the one-read-per-input caching benefit and can restore long
   arbitration paths; it is not an approved production correction. Preserve
   unique channel ROM storage where possible, acceptance metadata and commits.
   Verify lane masks, unique addresses, partial groups, parameter contention,
   reset/repeated inference and P=1/2/4 plus higher-P simulation. Measure area and
   timing before claiming a physical improvement.

3. **Retain the dispatcher timing cut unless a workload proves it costly.**
   `BankedReadDispatcher` full-queue restart bubbles are a focused follow-up,
   not justification for reconnecting fabric-ready through address reservation.
   If demonstrated, use registered credits/skid capacity while preserving
   reservation-before-response and stable requests. Run `BankedReadDispatcherSpec`,
   `BankedActivationMemorySpec`, parallel execution/Linear/Conv protocol tests
   and exact model checks. No independent gain is established by this report.

Do not remove commit barriers, reset gating, lane acknowledgements or banking
support to reduce the counter. None of the recommendations authorizes a hardware
patch. Simulation speed and routed frequency remain separate questions.

## 9. Reproduction and limitations

Experiments are isolated Git archives under
`/private/tmp/nn2hl-regression-investigation/{base,new,direct}`. Archives avoid
changing branch/index/worktree metadata and include the exact committed tracked
files; ignored model artifacts and vector directories were then copied unchanged.
Executed checks: **18 individual ModelTopTest cases passed**, with no failed,
aborted or skipped cases: ten exact-endpoint profiled matrix runs, four
profiling-disabled controls, two selector-only controls and two independent
dispatcher controls. The initial builds also compiled production and test Scala
sources successfully. P=1 was not rerun; its unchanged result above is supplied
benchmark evidence supported by unchanged scalar-path source.

The user checkout initially had no changes. The only intended checkout change is
this report. No CI sweep, synthesis, routing or device programming was run.

```bash
git merge-base b508d0735c0f2f6e99a7cb3b538643ab9d5f8574 8b470b039754dc7e07bda4b3138b0cfacdd7218f
git log --oneline b508d07..8b470b0
git log --graph --oneline --all -25
git log --first-parent --oneline b508d07..8b470b0
git diff --stat b508d07 8b470b0
git diff b508d07 8b470b0 -- src/main/scala/

# Create isolated committed-source copies (run from the user checkout):
mkdir -p /private/tmp/nn2hl-regression-investigation/{base,new,direct}
git archive b508d07 | tar -x -C /private/tmp/nn2hl-regression-investigation/base
git archive 8b470b0 | tar -x -C /private/tmp/nn2hl-regression-investigation/new
git archive 8b470b0 | tar -x -C /private/tmp/nn2hl-regression-investigation/direct
# Copy artifacts/ and verification/vectors/ into each corresponding directory,
# preserving bytes; never run reference generation for this comparison.

# In each isolated repository root, after copying the unchanged saved data:
python3 -B -m verification.reference.provenance --model simple_mnist_int8 --source integer --tests 1
sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 -Dtests=1 \
  -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true \
  -Dnn2hl.dualPortActivation=false 'testOnly top.ModelTopTest'
# Repeat for P=16, then 2/8/32. Baseline ignores the absent dual-port property.
# Repeat P=4/16 with nn2hl.profile=false to check diagnostic neutrality.
```

Logs use `{base,new,direct}-p<P>-{profile,plain}.log` in the experiment root.
The dispatcher controls use `direct-old-dispatcher-p<P>-profile.log`. After the
selector-only runs, overwrite only the disposable direct checkout's dispatcher
with `git show b508d07:src/main/scala/generator/BankedReadDispatcher.scala`
(run the Git command from the original repository), then repeat P=4/16.
`identity.json` records the hashes above; `production.diff` retains the inspected
Scala diff. Console lines `STAGE-MEASURE`, `PARAMETER-MEASURE`, `DELIVERY-MEASURE`
and `Vector 0: execution=` are the extraction points. Native commands initially
failed on the sandboxed sbt boot lock; the benchmarks were rerun with approved
cache/tool access. No dependencies were installed.

At the investigated revision, instrumentation required `nn2hl.verify=true`:
the buffered child gated its traffic ports on Verification while its wrapper
gated them on Profiling.
Profiling without verification would dereference absent child ports. That
diagnostic inconsistency is distinct from the measured cycle regression. It has
subsequently been corrected by gating both buffered child telemetry ports on
Profiling; the historical measurements above remain unchanged.

Passing one saved vector establishes equality for that tensor, not exhaustive
functional equivalence. Historical artifacts were not committed, so their exact
original identity cannot independently be certified. Matching the supplied cycle
totals provides additional evidence of workload equivalence. Higher-P simulation
does not establish physical support or timing closure. No unconditional counters,
prints or debug logic were added to production hardware.
