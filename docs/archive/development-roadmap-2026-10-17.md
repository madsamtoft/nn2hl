# Self-added TODO
- How is padding handled for Memory, does it compute automatically, etc?
> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.


# Development roadmap

Reprioritized 2026-10-17 after reviewing implementation, tests, CI, model
definitions and saved evaluation records. The initial review changed documentation
only; the subsequent functional-robustness milestone is recorded below and in
[its validation report](functional-robustness.md). Recorded passes describe
exercised cases, not formal equivalence or board execution.

## Scope and established baseline

Development order is **functional robustness → general hardware cleanup →
cross-model verification → reproducible P=1/2/4 evaluation → documentation**.
Correctness evidence gates hardware changes; evidence preservation can proceed
alongside every task. Keep model-specific behavior in model data.

- P=1/2/4 execution is functionally established with exact integer verification
  and routed internal 100 MHz timing. The lane architecture is not unfinished
  work. Default P remains 1.
- P=8 is functionally verified but fails setup timing. Further P=8 timing
  closure and P=16 scaling are backlog items, resumed **only on explicit
  request**. Existing P=8 regressions and P=16 structural tests may remain;
  they do not authorize further scaling implementation.
- Preserve batch one, one input/output and a single live tensor chain. No new
  operators, residual-graph allocator, memory architecture or arithmetic
  pipeline redesign is scheduled.
- Use [architecture](../architecture.md), [testing](../testing.md)
  and [verification](../testing.md) for contracts and commands.
  Historical reports' recommendations to proceed to P=8/P=16 are superseded
  by this roadmap; their measurements remain evidence for their recorded inputs.

## Ranked recommendations

Risk means exposure to a concealed functional error or invalid correctness
claim, not a demonstrated defect. Benefit is expected; resource savings require
measurement. Cost: S = localized work, M = several suites/flow steps,
L = substantial artifact preparation or FPGA evaluation.

| Rank | Recommendation | Correctness risk | Expected benefit | Cost | Bachelor thesis relevance |
| ---: | --- | --- | --- | --- | --- |
| 1 | Complete-model stalls/reset and bounded progress | High | Detect lost, duplicated or stale transactions across stages | M | High: functional robustness |
| 2 | Reference identity and explicit ONNX difference policy | High | Prevent stale-vector passes and overstated equivalence | S–M | High: trustworthy numerical claims |
| 3 | Multi-axis Softmax and layout/quantization combinations | High | Exercise supported cases beyond MNIST's common path | M | High: operator generality |
| 4 | Bounded hardware cleanup, starting with ROM mapping | Medium during changes | Reduce BRAM/control overhead without redesign | M | High: measured area tradeoffs |
| 5 | MLP, denoiser, then GAN generator at P=1/2/4 | Medium–high, unverified compositions | Establish reuse across architecture families | M–L | High: cross-model validity |
| 6 | Matching P=1/2/4 benchmark bundles | Low functional; high evidence risk | Comparable cycles, resources and timing | M–L | High: reproducible evaluation |
| 7 | Documentation, CI scope and failure diagnostics | Low–medium | Reliable commands and honest coverage claims | S–M | Medium–high: reproducibility |

### 1. Functional robustness and numerical confidence

- [x] **Extend complete-model protocol stress, crediting existing coverage.**
  `ModelTopTest` now runs two deterministic schedules at P=1/2/4 using the
  selected saved vectors. MNIST and the two-vector, 63-output pooling fixture
  pass input bubbles, early next-input readiness waits, sustained/final-packet
  output stalls, consecutive inference, partial-input reset, active reset and
  held-final-response reset. The existing CI mixed-chain fixture also passes
  at P=4 with three outputs, covering fewer outputs than lanes. Exact values,
  accepted ordering/counts, stable payload/masks/last, one accepted final
  marker, cancellation and reload are checked. See the
  [coverage matrix, seeds and results](functional-robustness.md).
  Existing focused memory/operator tests were not duplicated.
- [x] **Bound input progress as well as output progress.**
  `sendTensor` now has a finite budget, and `receiveTensor` bounds every
  stepped clock, including accepted transfers. Stress phases and guards are
  bounded and identify model/P, schedule, phase, accepted counts and interface
  state on failure. Four helper regressions pass. Ordinary MNIST cycle counts
  remain 4,701,797 / 2,346,486 / 1,173,628 at P=1/2/4; stress clocks are separate.
- [x] **Validate provenance at ordinary verification entry points.**
  Ordinary node/model suites and CI now share a strict preflight for model,
  ONNX, parameter and vector SHA256 identities, source, precision and exact
  canonical indices. New v2 manifests bind every model/node HEX file; duplicate
  indices/names, stale or missing files and interrupted generation are rejected
  before simulation. Legacy data requires an explicit opt-in, validates all
  available identities and is labeled UNVERIFIED with missing guarantees;
  incomplete v2 manifests cannot bypass checks. See the
  [policy and commands](../testing.md#provenance-preflight-and-legacy-compatibility)
  and [validation record](reference-provenance.md). Saved MNIST data was
  not regenerated: all 16 nodes and the ordinary model pass at P=1/2/4 in
  explicitly labeled legacy compatibility, retaining 4,701,797 / 2,346,486 /
  1,173,628 model cycles. Strict CI node/model verification also passes with
  deterministically revalidated, byte-identical CI HEX files.
- [ ] **Separate integer correctness from ONNX semantic agreement.**
  Generation already computes and records both sources. Saved MNIST evidence
  records one output differing from ONNX by one unit; the CI Softmax fixture
  has reviewed one-unit differences. Preserve strict integer equality, run
  ONNX comparisons on identical inputs, and reject new unexplained differences.
  Record reviewed differences by artifact/input identity and position/value,
  following `ci.check_references`, rather than a blanket tolerance. Node
  references remain integer even in ONNX mode. Do not reimplement existing
  comparison support or assume an approximate operator is universally exact.
- [ ] **Cover supported Softmax grouping and boundaries.**
  `SoftmaxTest` numerically exercises one-dimensional vectors;
  `MemoryHandlerOperatorsSpec` covers a two-output scalar fallback, while
  `SchedulingPlanSpec` plans multiple axes without numerical execution.
  Add singleton axes and non-last axes with both outer and inner groups,
  equal/extreme logits, consecutive vectors and stalls/reset in each of the
  three passes. Test through P=1/2/4 execution, preserving scalar normalization
  groups. Compare grouped integer results and selected independent ONNX cases.
  Include a supported spaced-view input or prove the planner selects the
  required compaction boundary.
- [ ] **Close combinations rather than duplicate arithmetic tests.**
  Requantize already has exhaustive INT8, ties/saturation, elastic-stage and
  alternate-precision cases; Tanh has a complete activation-range case.
  `QuantizationTransitionSpec` covers ordered conversions around views at
  scalar execution. Extend only missing P=2/4 combinations of changed zero
  points, consecutive conversions, packed/spaced aliases, compaction,
  stored/chained execution and final partial packets. Use signed extrema
  and independently calculated tie cases. Check supported width/shape/scale
  guards and rejection of unsupported Conv attributes and graph shapes;
  extraction success must not imply hardware support.

The [protocol coverage matrix](functional-robustness.md) records exercised
cases and deterministic schedules. CI now accepts P=1/2/4 and selects the
same mixed-chain integer fixture at all three P values, preserving discovery,
nonempty JUnit checks and separate report directories. Hosted CI/cold-cache
validation remains distinct from local runs. Reference provenance enforcement
is complete; additional Softmax groups, layout/quantization combinations and
broader numerical source-comparison coverage above remain open.

### 2. General hardware cleanup and resource overhead

No remaining buffer or arithmetic core is proven removable by this review.
Prioritize these bounded investigations, retaining memory latency, arithmetic,
reservation and physical-commit contracts:

- [ ] **Size-aware mapping of small parameter ROMs.**
  [ParameterMemory.v](../../src/main/resources/ParameterMemory.v) forces block
  RAM at every depth. The [scaling audit](parallel-scaling-analysis.md)
  attributes 12 P=4 BRAM tile equivalents to tiny bias/weight ROMs containing
  20,032 useful bits. This is an allocation upper bound, not promised savings.
  Evaluate a depth/width-based distributed-ROM option for small partitions,
  preserving enabled one-clock responses and exact initialization. Compare
  LUT/FF/BRAM and routed timing at P=1/2/4; reject unacceptable LUT/routing
  cost. Load the synthesis skill when doing this work.
- [ ] **Explain the P=2 Linear FF anomaly before optimizing it.**
  The audit reports Main Linear at 1,383 FF for P=2 versus 583 for P=4,
  with 562 local FF per P=2 `LaneLinear` already after synthesis. Source
  feeder state does not explain that count. Query saved checkpoint cells,
  ROM lowering and enables, then trace to `LinearParameterBanks.scala` and
  parameter RTL. Do not promise a removable register count or infer a cause
  from hierarchy totals alone.
- [ ] **Review selection/address overhead at fixed P.**
  `LaneTraversal.physical` builds block-threshold muxes for spaced tensors;
  Softmax dynamically indexes group state and has exponential lookups in
  separate passes. Inspect emitted RTL and matched hierarchy for a
  demonstrated expensive case before local constant specialization or
  combinational expression sharing. Do not change throughput or add pipeline
  boundaries. Preserve non-power-of-two shapes and intermediate rounding.
- [ ] **Distinguish obsolete abstractions from inferred hardware.**
  `Flatten`/`Reshape` modules are pass-through compatibility source; current
  `NodeBuilder` implements views by stream shape aliasing. Removing these
  classes alone has no demonstrated area benefit. Stored compaction remains
  necessary for incompatible layouts; stored-mode switches remain useful
  comparison paths. `LaneWork` descriptions are elaboration contracts, not
  controllers. `StoredConv`/`StoredLinear` still own required P=1 ROM delivery;
  scalar hold registers align synchronous parameters. Preserve these unless
  caller and emitted-hardware evidence proves a specific part unnecessary.
  Fabric responses, dispatcher metadata/operand queues, result queues and
  write packets also serve distinct reservation/drain contracts. Zero MNIST
  backpressure does not establish redundancy; collect occupancy evidence
  before queue-capacity proposals. Verify measurement counters remain absent
  from production RTL.

Measured context: the historical audit attributes 16 BRAM tiles to activations
at every P and parameter growth from 115 to 148 tiles at P=1→4, with unchanged
learned bits. This is partition/mapping waste, not full-ROM duplication. Its
P=4 fabric was 2,395 LUT; the retained factored-control P=4 route reports
1,804 LUT. Use the latter as the new candidate baseline, not the superseded
fabric total. For each cleanup: focused tests, affected model comparisons,
before/after emitted structure and matching resource evidence; route when
claiming timing or accepted FPGA area improvements. Module-count reduction
alone is not a hardware optimization.

### 3. Cross-model verification using supported architectures

Configured training names are not verified-hardware claims. Current local
production artifacts include `simple_mnist` and `mnist`, not MLP, denoiser or
GAN generator. CI's synthetic mixed chain covers the supported operator
families at P=1, but does not replace production architecture verification.

| Order | Architecture | Distinct coverage and next evidence |
| ---: | --- | --- |
| Baseline | `mnist`, `simple_mnist` | Reuse saved integer inputs. MNIST has all 16 expanded nodes and complete-model evidence through P=8; simple-MNIST has historical results, but the scaling audit found 21 artifact/vector identity mismatches, so reestablish matching provenance before comparison. |
| 1 | `mlp` | Flatten prefix, four Linear layers and ReLU/requantization boundaries; isolates dense-stage ownership from convolution. |
| 2 | `denoising_cnn` | Three padded Conv layers without pooling/dense output, retaining spatial image output; checks Conv→Conv transitions and full-image drain. |
| 3 | `gan` → `gan_generator_int8` | Dense expansion, Tanh and final Reshape; checks nonlinear output quantization, large output packets and final view. Discriminator uses unsupported LeakyReLU/Sigmoid and is outside scope. |

- [ ] Inventory ONNX/checkpoints and export compatibility first; prepare missing
  artifacts as a dedicated task without retraining existing baselines. Use
  deterministic small fixtures for missing combinations when preparation is
  costly; label them synthetic rather than trained-model evidence.
- [ ] For each compatible architecture, run every expanded node and complete
  model at P=1, then P=2/4 on identical preserved vectors. Start with a small
  multi-vector fixed-seed set, then add directed boundary inputs based on
  coverage. Compare integer outputs exactly, document ONNX differences
  separately, and compare chained/stored or view/compaction paths where
  relevant. FPGA builds are not required for simulation evidence.
- [ ] Publish per-model/P outcomes: preparation, extraction, unsupported
  attribute/graph, elaboration, native compilation, timeout or numerical
  mismatch. A failed compatibility check is a scoped finding, not automatic
  authorization for a new operator or architectural feature.

Exit: MNIST plus at least MLP and denoiser have reproducible node/model results
at P=1/2/4; GAN generator follows if its artifacts fit existing contracts.
Report unsupported or resource-limited configurations explicitly.

### 4. Reproducible P=1/2/4 evaluation

- [ ] Create one run manifest/table schema and isolated run directories for
  source revision plus dirty patch, ONNX/JSON/HEX/reference hashes, seed/vector
  indices, precision, P, chain/view switches, verification flag, simulator/
  compiler/JDK/sbt and Vivado versions, part, full active constraints,
  directives and flow stage. Retain commands, RTL/initialization files, logs,
  JUnit, reports and checkpoints with checksums. Archive ignored `build/`
  evidence outside the checkout with a documented retrieval location; local
  file links alone do not make thesis results reproducible.
- [ ] Evaluate the retained source first, reusing identity-matched routes
  where justified. P=1 RTL was byte-identical and P=4 has a fresh retained
  route; fresh P=2 numerical equality does not substitute for a matching
  retained-source route. Obtain that comparison before publishing a single
  current-revision P=1/2/4 area table. Label older route families separately.
- [ ] Report complete-model cycles with setup/input/compute/output boundaries,
  stage cycles, speedup/efficiency and lane/traffic counters where available.
  Separate stressed runs from cycle baselines. Mark uninstrumented counters
  unavailable rather than zero; overlapping lane-clock counters are not
  additive lost model cycles. Explain pooling's scheduler-overlap benefit
  and the ten-output Linear imbalance rather than assuming ideal scaling.
- [ ] Pair cycles with routed LUT/FF/BRAM/DSP, setup WNS/TNS, hold/pulse width,
  route status and unconstrained-endpoint/methodology/DRC evidence. Separate
  synthesis estimates from routes and identify BRAM tile units. Prioritize
  MNIST plus one verified dense and one verified convolutional architecture,
  with P=1 first if FPGA cost requires staging. Report capacity failures.
  Internal 100 MHz acceptance is not UART/board measurement; latency from
  cycles/100 MHz is derived, and slack-derived Fmax is an estimate.

### 5. Documentation and workflow reproducibility

- [ ] Reconcile remaining support guidance: root and `src/test/AGENTS.md`
  still describe P=1-only execution. The verification guide and CI docs now
  describe strict provenance and exact node coverage. Link one support/evidence
  matrix from architecture/testing/verification instead of duplicating changing
  support claims or suite counts.
- [ ] Preserve CI fixture/hash checks, deterministic seed support, source
  separation and suite/JUnit guards. Capture hosted CI/cold-cache results
  and exact dependency versions with evidence; local validation does not
  establish a completed hosted run.
- [ ] Audit Vivado failure paths before extending diagnostics. Scripts already
  emit timing/methodology results and gate negative setup/hold slack. Ensure
  early failures preserve warnings/errors with source context, configuration
  and partial reports per run/stage; `vivado/messages/` and reused output
  paths must not destroy comparison evidence.

## Deferred backlog: preserve, do not continue implementation

### P=8 timing closure and P=16 scaling

Full evidence and commands remain in [P=8 validation](parallel-p8-validation.md)
and [P=8 timing investigation](parallel-p8-timing.md), with candidate
snapshots/reports/checkpoints under `build/p8-timing/`. The local
`factored-control/acceptance.json` records **181 passing configured cases**:
161 focused cases, 17 saved P=8 node/model cases and three lower-P complete
models. Every P=8 candidate retains 589,249 model cycles with matching recorded
traffic; P=1/2/4 cycles are 4,701,797 / 2,346,486 / 1,173,628.

| Routed P=8 candidate | LUT / FF | BRAM / DSP | WNS, ns | TNS, ns | Failing setup endpoints |
| --- | ---: | ---: | ---: | ---: | ---: |
| Original | 22,407 / 10,423 | 173 / 144 | −1.764 | −2,494.949 | 3,529 |
| Write one-hot | 20,615 / 10,414 | 173 / 144 | −1.964 | −2,613.342 | 3,289 |
| Factored control, retained | 20,746 / 10,413 | 173 / 144 | −0.814 | −71.373 | 465 |
| Registered control, rejected | 21,257 / 10,746 | 173 / 144 | −1.120 | −353.504 | 1,352 |

These use Vivado 2026.1 build 6511674, `xc7a200tfbv484-1`, six threads,
default directives and identical active 10 ns board constraints. All routes
complete and pass internal hold/pulse-width checks; negative setup means no
P=8 candidate is accepted at 100 MHz. The retained candidate has +0.035 ns hold
and +3.750 ns pulse-width slack with no unconstrained internal endpoints.
External RESET/UART delays remain unspecified; no board signoff follows.
Its matching P=4 route closes at **+0.150 ns WNS, zero TNS**, using
**7,627 LUT / 5,585 FF / 164 BRAM / 72 DSP**. Candidate 3 metadata registers
and stage-activation changes were rejected and are not in retained source.

Preserve these deferred investigation topics without scheduling implementation:
per-bank issue/admission dependencies, stage activation→Conv parameter grant→
MAC enable (501-load fanout on the retained worst path), and parameter response
selection. New registered boundaries require separate authorization, protocol
design, exact regression and cycle/area/timing measurements. P=16 has structural
elaboration evidence only; functional/routed scaling needs an explicit request
and reassessment of P=8 bandwidth/routing limits first.

### Other deferred work

- Residual graphs/`small_resnet`, Add, and new operators: outside the current
  single-chain contract and unnecessary for this verification campaign.
- UART/board numerical comparison: later evidence, after the tensor interface
  matrix and reproducible P=1/2/4 evaluation; keep its claims separate.
- Larger ROM packing or shared datapath/scheduler redesign: first measure
  bounded mapping/cleanup options; no architecture extension is scheduled.

## Completed or superseded planning items

Parallel traversal/storage/scheduling, shared scalar parameter delivery,
operator chaining, tensor-view elimination, unified numerical precision,
seeded references with manifests, original-ONNX comparison and CI fixture/suite
guards already exist. Their remaining coverage/reproducibility gaps are listed
above. JSON/HEX loading, operator tests and Linux/macOS Verilator 5.044 model
verification also exist. The old unscoped critical-path list and “implement
actual model parallelism” task are superseded by measured milestones and the
explicitly deferred scaling backlog.
