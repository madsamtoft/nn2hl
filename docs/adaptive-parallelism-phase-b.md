# Adaptive parallelism Phase B: inactive scalar chains

## Scope and evidence

Phase B selects nonempty scalar-chain assignments during Scala elaboration.
Global parallelism remains the maximum permitted compute count and the unchanged
activation-memory/transaction width. No Phase C memory or arbitration change is
included. Sources, failed attempts, commands, generated circuits and measurements
are preserved in [`build/adaptive-parallelism-phase-b`](../build/adaptive-parallelism-phase-b/).

Initially this checkout contained only `simple_mnist_int8` and its strict saved
one-vector cohort. The initial MNIST
[preflight](../build/adaptive-parallelism-phase-b/mnist-preflight.log) records
the missing artifact. The user subsequently authorized `make reference MODEL=mnist`
to create the missing model and reference cohort. That preparation uses the
normal five-epoch CPU QAT/export/extraction workflow; its
[log](../build/adaptive-parallelism-phase-b/mnist-reference-prepare.log) is preserved.
Once created, the cohort is held fixed across before/after checks.

The original Phase A/scaling raw-evidence directories and original MNIST artifact
hashes are still unavailable. Fresh baselines use preserved pre-patch sources
with the newly prepared artifact. Historical resource numbers are not a
content-matched comparison for a newly trained model. Supplemental
`simple_mnist_int8` checks retain their original, unchanged saved cohort.

## Assignment and instantiation

Previously every parallel stage instantiated G scalar `ExecutionStage` chains,
including zero-work assignments; only Softmax used a single chain. The new
`BankedExecutionStage.activeLaneIds` derives original logical IDs from the
existing schedules. C is the selected ID count; S remains G for parallel heads.
The pre-existing scalar fallback retains its scalar traversal and stride 1.

| Head | Selected original lane IDs | Scheduling authority |
| --- | --- | --- |
| Buffered Conv | `0 until min(G, outChannels)` | `channel = group * G + lane`; all spatial positions share a snapshot |
| Linear | IDs with nonzero `StagePlan.laneWork(lane, G).outputs` | Features `lane, lane+G, ...`; complete input reduction per feature |
| MaxPool | Same flat-output selection | Complete pooled elements across channels and spatial positions |
| Standalone ReLU / Requantize / Tanh | Same flat-output selection | Logical elements `lane, lane+G, ...` |
| Materialized Flatten / Reshape | Same flat-output selection | Stored copy/compaction traversal; eliminated aliases still instantiate no stage |
| Softmax | ID 0 | Original scalar, multi-pass normalization traversal |
| Fused tails | Inherit the head's selected IDs | Tail consumes precisely that head chain's outputs |

`DirectBankedExecutionStage` uses its original flat assignment even for its
retained direct-Conv component path. Production banked Conv selects the buffered
path in the unchanged wrapper. Selection never substitutes C into a power-of-two
banking or traversal parameter. For example, ten Linear outputs at G=64 retain
IDs 0–9 and stride 64.

Only selected chains allocate scalar arithmetic, fused tails, traversal, local
output position/count state and two-entry result queues. Buffered Conv allocates
acceptance state only for its selected chains. Active output assertions are
unchanged; an inactive Conv chain and its assertion are never constructed.

The direct dispatcher retains all G operand FIFOs, credits, metadata and packet
positions. Omitted request descriptors and readiness are inactive. Stage outputs
map result queues back to their original IDs; omitted write positions have false
enables and zero address/data. G-wide telemetry likewise reports zero activity
for omitted compute chains. Buffered Conv refill can still use any of the G
request positions: compute inactivity does not mask refill traffic.

Result capture, queue depths, stable stalled packets, aggregate element count,
final-packet generation and the executor's physical write-commit barrier retain
their existing contracts. No completion contribution is awaited from a removed
chain. Per-lane output count/final assertions remain on every constructed chain.

## Modified sources and structural checks

- `src/main/scala/generator/BankedExecutionStage.scala`: static selection, direct
  chain/queue replication, inactive ties and original-ID result packing.
- `src/main/scala/generator/BufferedConvStage.scala`: selected compute owners and
  compact acceptance state with unchanged global controller/parameter arguments.
- `src/main/scala/generator/BankedModelExecutor.scala`: actual compute-count
  diagnostics; singleton parallel work is not labeled a Softmax fallback.
- Existing `ParallelConvSpec`, `ParallelLinearSpec`, `ParallelExecutionSpec`:
  hierarchy counts, assignment bounds, original IDs, queues/tails, stalls/reset,
  spatial pooling, materialized views, Softmax structure and dual-port execution.
- `docs/architecture.md`: maximum-parallelism and zero-work-chain semantics.

The structural tests inspect instance declarations in pre-optimization CHIRRTL,
including `ExecutionStage`, scalar arithmetic, fused tails, result queues and
direct lane traversal. Small-P full executors retain global activation-bank and
parameter-capacity checks. Higher-P count sweeps elaborate stages directly;
complete generated MNIST hierarchies provide the high-P global-fabric evidence.
Small synthetic fixtures isolate the requested MNIST channel/feature counts;
the full saved model is checked separately:

| G | Previous Conv/Linear MACs | Verified selected MACs | Per-stage selected counts |
| --- | ---: | ---: | --- |
| 8 | 32 | 32 | 8, 8, 8, 8 |
| 16 | 64 | 58 | 16, 16, 16, 10 |
| 32 | 128 | 106 | 32, 32, 32, 10 |
| 64 | 256 | 170 | 32, 64, 64, 10 |

These are instance counts, not mapped DSP counts. At G=64 the measured source
reduction is 86 MAC chains. The pool stages can retain all 64 chains even with
fewer channels because their spatial-output assignments are nonempty.

## Verification results

Production `sbt compile` passed, including restoration after the preserved-source
baseline runs. The final focused results comprise **219 tests across 12 suites**,
plus **17 pipeline-on tests**. All passed; suite counts and original report paths
are in [`test-results.json`](../build/adaptive-parallelism-phase-b/test-results.json).
The checks include 62 Conv, 33 Linear, 27 execution, 10 dispatcher and 61 banked
activation-memory cases. Both dual-port and ordinary bank configurations are covered.

The strict, frozen one-vector MNIST cohort passed every paired configuration below.
P=1/2/4 also passed exact saved-reference output checks. No reference or expectation
was changed after preparation. Each paired run matches the supplied historical
inference count, and every saved measurement line matches the fresh pre-patch run:

| G | PIPELINING | Before cycles | After cycles | Identical measurement lines |
| --- | ---: | ---: | ---: | ---: |
| 8 | 0 | 587545 | 587545 | 77 |
| 8 | 1 | 588143 | 588143 | 77 |
| 16 | 0 | 305161 | 305161 | 133 |
| 16 | 1 | 305714 | 305714 | 133 |
| 32 | 0 | 153223 | 153223 | 245 |
| 32 | 1 | 153538 | 153538 | 245 |
| 64 | 1 | 79915 | 79915 | 469 |

The comparison includes transaction cycles, all seven individual stage cycles,
physical reads, read/write stalls, conflicts, padding, every global lane's input/
output counts, parameter delivery and completion-related waits. All **1,379**
profile lines match exactly. Full per-stage values and hash validation are in
[`mnist-comparison.json`](../build/adaptive-parallelism-phase-b/mnist-comparison.json).
P64/off has no claimed baseline or pass.

Before MNIST preparation, supplemental `simple_mnist_int8` P8/P16 runs at both
pipeline settings also passed exact saved references and identical cycles/traffic
([comparison](../build/adaptive-parallelism-phase-b/supplemental-comparison.json)).
Its unfinished P64 baseline and P32 after-run were deliberately interrupted to
prioritize MNIST; they are not RTL failures or passing results.

### Failed attempts and test-host settings

- The first native attempt failed because the installed GCC/Verilator PCH include
  combination could not load its generated header. Subsequent tests disabled the
  unused PCH includes through Make settings; syntax-only PCH recipes avoid writing
  headers that are never consumed. No repository compiler/backend code changed.
- The first extended structural sweep exhausted the default 4 GiB test heap while
  repeatedly constructing full G=64 fabrics. The final sweep counts stage hierarchy
  directly; full MNIST generation separately checks the global fabric.
- Temporary snapshot/PCH output exhausted the 16 GiB `/tmp` quota, interrupting
  native builds before simulation. Snapshots and compiler/JVM temporary files were
  moved under the workspace evidence directory; failed attempts remain preserved.
- Three new execution fixtures initially omitted required input quantization.
  Their metadata was corrected, and all 27 execution tests passed in a separate
  rerun. The initial 216-pass/3-failure aggregate and the corrected full-suite
  report are both retained; final counts combine the corrected report with the
  other 11 passing suite reports.

Native simulation uses Verilator 5.044, four compiler jobs and the existing 5,000
statement split threshold. Test-only Make settings are
`VK_PCH_I_FAST= VK_PCH_I_SLOW= CFG_CXXFLAGS_PCH=-fsyntax-only`.
`TMPDIR` and Java's `java.io.tmpdir` select disk-backed directories in the evidence
root. G>=32 saved-model/generation commands use an 8 GiB forked heap; lower-G
runs retain the 4 GiB default. These are host resource settings, not hardware
configuration flags. Exact baseline/after commands and outcomes are recorded in
`before-mnist-runs.json`, the isolated model snapshot's `after-mnist-runs.json`,
and each configuration's logs.

## RTL and synthesis

[`rtl-inspection.json`](../build/adaptive-parallelism-phase-b/rtl-inspection.json)
recursively traverses the complete emitted board hierarchy, rather than counting
shared module definitions. P16/on, P32/on, P64/on and P32/off all pass:

| Configuration | MACs before → after | Scalar chains before → after | Global activation banks |
| --- | ---: | ---: | ---: |
| P16/on | 64 → 58 | 97 → 91 | 32 → 32 |
| P32/on | 128 → 106 | 193 → 171 | 64 → 64 |
| P64/on | 256 → 170 | 385 → 299 | 128 → 128 |
| P32/off | 128 → 106 | 193 → 171 | 64 → 64 |

At P64, the seven stages retain compute counts **32, 64, 64, 64, 64, 10, 1**,
with original IDs in each stage. Before pruning, Conv1 emits 32 constant-false
assertions; the complete after RTL emits none. All active scalar-chain subtree
hashes match their original paths. Hashing removes source locations and module
serial names, recursively substitutes child-module hashes, and preserves the
remaining FIRRTL structure.

Both versions have identical global activation-memory, dispatcher, Conv controller
and cache structural hashes, and identical parameter initialization-file sets.
There are still five G-wide dispatchers and two Conv controllers/caches. P64 keeps
404 parameter-memory bank instances. Conv1's depth-one cache retains 96 unreset
signed storage registers at P32 and 192 at P64, plus its enabled response registers
and the existing two snapshots. Conv2 retains deeper RAM storage. The Phase A
specialization and G-wide refill geometry are unchanged.

Generation-only P32/off invocations used the same 8 GiB heap and measured largest
child-process RSS of **8439.1 MiB before / 7256.2 MiB after**, with elapsed command
times **57.1 s / 50.1 s**. These are observed JVM/command measurements, not aggregate
machine memory or FPGA storage, and are not a controlled host performance benchmark.
Combined simulation-plus-generation invocation peaks were 1601.0/1691.5 MiB for
P16/on, 6553.6/6437.2 MiB for P32/on, and 8955.3/8938.2 MiB for P64/on (before/after).
Per-configuration `time.json` and `rtl-time.json` retain the raw measurements.


### Mapped resources

All seven isolated synthesis commands completed with zero errors and zero critical
warnings. They use Vivado 2026.1 (build 6511674), `ShengtengMiniTop`,
`xc7a200tfbv484-2`, the production Mini constraints, 50 MHz board input and PLL
100 MHz internal clock. `DUALPORT=false`, requantization/Softmax precision 32/24,
default synthesis directives and thread settings `FPGA_THREADS=2`,
`FPGA_SYNTH_THREADS=1`, `FPGA_IMPL_THREADS=2` are unchanged. Exact commands, exit codes and
durations are in
[`synthesis-runs.json`](../build/adaptive-parallelism-phase-b/synthesis-runs.json).
Each run has its own RTL, parameter files, project, checkpoint and reports under
[`synthesis/`](../build/adaptive-parallelism-phase-b/synthesis/).

Matched synthesis uses the newly prepared MNIST cohort and preserved pre-patch
sources. LUTRAM below means distributed RAM LUTs; BRAM is measured in 36-Kbit tiles.

| Configuration | Version | LUTs | FFs | LUTRAM | BRAM tiles | DSPs |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| P16/on | Before | 50,280 | 22,315 | 4,326 | 164.5 | 280 |
| P16/on | After | 51,188 | 22,322 | 4,324 | 164.5 | 280 |
| P32/on | Before | 140,459 | 39,027 | 6,894 | 212 | 520 |
| P32/on | After | 140,914 | 39,026 | 6,874 | 212 | 520 |
| P32/off | Before | 196,891 | 33,466 | 6,916 | 212 | 520 |
| P32/off | After | 196,384 | 33,452 | 6,874 | 212 | 520 |
| P64/on | After | 449,942 | 72,337 | 14,282 | 272.5 | 740 |

| Matched after − before | LUTs | FFs | LUTRAM | BRAM tiles | DSPs |
| --- | ---: | ---: | ---: | ---: | ---: |
| P16/on | +908 | +7 | −2 | 0 | 0 |
| P32/on | +455 | −1 | −20 | 0 | 0 |
| P32/off | −507 | −14 | −42 | 0 | 0 |

The historical Phase A numbers remain
51,249/22,314/4,326/165/280 (LUT/FF/LUTRAM/BRAM/DSP) for P16/on,
139,635/39,019/6,892/213/520 for P32/on and
195,517/33,462/6,890/213/520 for P32/off. They are not measurements of this patch.

Pruning removes source hardware but does not yield equivalent mapped DSP savings:
the paired DSP and BRAM totals are unchanged. LUTs increase slightly at P16/on and
P32/on and decrease at P32/off. Whole-design mapping also changes in structurally
unchanged components: for example, P16's fabric maps to 27,923 LUTs before and
29,042 after, while its Linear2 stage falls from 1,344 to 1,314 LUTs. Structural
hash equality does not imply identical mapped utilization. These observations do
not isolate a particular synthesis pass as the cause.

P64/on completes synthesis without `Synth 8-6058`; the absent Conv1 chains no
longer contribute constant-false assertions. There is no fresh P64 pre-patch
synthesis comparison. Its log reports intermediate DSP demand of **840 against
740 available** (`Synth 8-3323`), followed by 100 rejected DSP allocation candidates;
the final utilization report contains **740 DSPs**. Together these indicate DSP
pressure and remapping into fabric under the default flow, not 840 physical DSPs
or a measured 86-DSP reduction. No DSP override or unrelated architecture change
was introduced.

The `synth_design` warning totals are 375/363 (P16 before/after), 497/997
(P32/on), 497/997 (P32/off), and 502 (P64 after). Existing memory collision and
output-register/pipeline warnings remain in the logs; warning suppression,
assertion weakening and memory inference attributes were not used to obtain
success. Full resource rows, warnings and log-derived memory measurements are in
[`resources.json`](../build/adaptive-parallelism-phase-b/resources.json).

### Hierarchical utilization and host memory

These after-synthesis LUT/DSP pairs are inclusive stage totals: parameter storage,
queues, traversal and fused tails are included alongside each head operator.
They must not be summed with their descendant operator rows. Full retained
operator rows are in `resources.json` and every `synth_hierarchy.rpt`.

| Component | P16/on LUT / DSP | P32/on LUT / DSP | P32/off LUT / DSP | P64/on LUT / DSP |
| --- | ---: | ---: | ---: | ---: |
| Global fabric | 29,042 / 0 | 105,268 / 0 | 160,895 / 0 | 387,925 / 0 |
| Conv1 stage | 4,124 / 80 | 5,976 / 160 | 6,139 / 160 | 5,498 / 128 |
| Pool1 stage | 2,795 / 0 | 5,162 / 0 | 4,984 / 0 | 12,314 / 0 |
| Conv2 stage | 6,481 / 64 | 9,769 / 128 | 9,707 / 128 | 12,431 / 256 |
| Pool2 + Flatten/Requantize stage | 2,891 / 32 | 6,049 / 64 | 5,933 / 64 | 13,971 / 60 |
| Linear1 stage | 3,475 / 64 | 6,032 / 128 | 6,053 / 128 | 13,136 / 256 |
| Linear2 stage | 1,314 / 40 | 1,433 / 40 | 1,467 / 40 | 1,352 / 40 |
| Softmax stage | 437 / 0 | 448 / 0 | 438 / 0 | 449 / 0 |

P64's remaining stage resources show where storage and control remain:

| Component | FFs | LUTRAM | BRAM tiles |
| --- | ---: | ---: | ---: |
| Global fabric | 36,076 | 0 | 64 |
| Conv1 | 4,338 | 508 | 16 |
| Pool1 | 5,504 | 4,224 | 0 |
| Conv2 | 10,047 | 1,332 | 32 |
| Pool2 + Flatten/Requantize | 6,413 | 4,128 | 0 |
| Linear1 | 6,134 | 3,584 | 155.5 |
| Linear2 | 807 | 448 | 5 |
| Softmax | 311 | 54 | 0 |

Vivado's logged peak memory in MB is 4,222.812/4,230.098 for P16/on,
5,516.004/4,951.520 for P32/on and 7,283.570/7,286.098 for P32/off (before/after).
P64 logs 17,131.719 MB by that metric; its separate overall peak physical-memory
PSS metric is 25,959.476 MB. These tool metrics have different scopes and should
not be compared directly with generation-only child-process RSS. The P64 command
took 10,814.6 seconds. Raw timing and process-memory samples remain in each run's
`time.json` and logs.

### Capacity and timing limits

The device provides 134,600 LUTs, 269,200 FFs, 365 BRAM tiles and 740 DSPs.
P16/on is within synthesis resource capacity. P32/on exceeds LUT capacity by
**6,314** (104.69% utilization), P32/off by **61,784** (145.90%), and P64/on by
**315,342** (334.28%); P64 also consumes all DSPs. None of those larger
configurations appears capable of fitting the unchanged target.

No place-and-route or programming was run. Synthesis success does not establish
physical fit or routed 100 MHz timing, including for P16. This investigation
establishes elimination of the P64 assertion blocker, not P64 physical support.

## Evidence limits and next optimization

The original raw Phase A profiling logs are unavailable. Fresh baselines provide
the detailed comparison: all seven match the supplied inference
counts, and before/after preserve every saved stage/lane/parameter/delivery line
exactly. This is not recovery of the historical raw evidence. Numerical evidence
uses one frozen saved vector plus synthetic boundary/stall/reset cases, not formal
equivalence or exhaustive input coverage. P64/off has no supplied baseline and
remains outside the claimed comparison. Final source/cohort hashes, test totals,
report/checkpoint existence and document links were checked in
[`final-verification.json`](../build/adaptive-parallelism-phase-b/final-verification.json).

The unchanged G-wide fabric is the clearest next resource investigation: its
105,268 LUTs at P32/on and 387,925 at P64/on account for about 74.7% and 86.2% of
their respective totals. Dispatcher/fabric storage and routing, repeated host-side
Linear partition construction, and P64 DSP pressure are separate follow-up work.
Conv cache geometry, refill width, snapshot preparation and memory pipeline
boundaries remain outside this patch. No Phase C changes, commits or pushes are
included.
