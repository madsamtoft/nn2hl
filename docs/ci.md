# CI regression coverage

`.github/workflows/tests.yml` runs on pushes to `main`, pull requests targeting `main`, and explicit manual dispatch. Other branch pushes do not start it. Push and PR branch filters follow [GitHub's documented event semantics](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow). Older runs are cancelled only for PR updates; main pushes are not cancelled by this workflow.

## Jobs and coverage

| Job | Selection | Coverage |
| --- | --- | --- |
| Python regressions and deterministic fixtures | `python -m ci.run_python` | All discovered Python modules: extraction/export, references/provenance, Make, mocked UART/FPGA orchestration, synthetic training and CI failure guards; runner reports actual counts |
| Scala/Chisel matrix | Eleven explicit `ci.run_scala <group>` selections below | All 58 non-model suites, each assigned exactly once; serial suites within each job, independent jobs on fresh hosted runners |
| Scala and Chisel unit/integration tests | Aggregate of the Scala/Chisel matrix | Preserves the original required-check name; passes only when every group succeeds |
| Generated model and node verification | Five `ci.run_scala model` invocations | Loader, every expanded node and complete model with inference-cycle measurements using two saved vectors. Chain/integer runs at P=1/2/4; chain/ONNX and Softmax/integer run at P=1 |

All compiled Scala suite classes are classified in `ci/scala-suites.json`. `sbt ciDiscover` supplies compiled `Test / definedTests`; added, renamed, removed or unclassified suites fail the inventory check. Each invocation removes stale JUnit reports and requires exactly the selected suite names, positive case counts, complete case records, and no failures/errors/skips. Node test counts must equal the expanded model graph; complete-model reports must contain the reference and inference-cycle case. Python discovery visits every `test_*.py` module in tests/ and verification/, requires nonzero cases in each, and rejects skips, expected failures and failures.

### Independent Scala/Chisel jobs

The explicit matrix in `.github/workflows/tests.yml` matches every non-model key
in [the suite inventory](../ci/scala-suites.json). Each entry downloads the same
read-only fixture archive into its own checkout, uses the existing setup actions,
and runs on a separate `ubuntu-24.04` hosted runner. Jobs can run concurrently
up to the account's capacity. `fail-fast: false` lets successful groups finish
and preserves their reports when a peer fails. Each group has a 60-minute timeout
and unique `scala-test-results-<group>` / `scala-failed-simulations-<group>`
artifacts, and can be rerun independently in Actions. The aggregate `scala` job
uses `always()` and rejects failed, cancelled or skipped matrix results. Its
unchanged check name avoids requiring a branch-protection migration; remote
rulesets could not be inspected (GitHub returned 404).

The original inventory was recorded before editing the workflow. Comparing its
58 `unit` entries with the flattened matrix selections proved equal sets and
exactly one membership per suite. The three `model` entries and all five model
invocations remain unchanged. There are no ScalaTest case/name filters. Test
counts, seeds, assertions, simulator selection, verification and numerical flags
are preserved. The seven existing banked-memory suites already share one
abstract behavior class; this change adds no suite splits or test-body edits.

| Group (CLI argument) | Exact suites | Historical test time (minutes) |
| --- | --- | ---: |
| `operators` | `operators.ConvSerialSpec`, `operators.ConvTest`, `operators.ConvThroughputSpec`, `operators.FlattenTest`, `operators.LinearTest`, `operators.MaxPoolTest`, `operators.ParameterAddressSpec`, `operators.ReLUTest`, `operators.RequantizeTest`, `operators.ReshapeTest`, `operators.SoftmaxTest`, `operators.TanhTest`, `operators.common.DivideRoundEvenSpec`, `operators.common.MACTest`, `operators.QuantizedAddSpec` | 20.2 |
| `control-memory` | `controller.ConvChannelAddressSpec`, `controller.LayerMemorySpec`, `controller.PoolAddressSpec`, `controller.ReadLayoutSpec`, `controller.SharedWindowControlSpec`, `controller.WindowControlSpec`, `controller.LaneTraversalSpec`, `generator.DirectMemoryReadSpec`, `generator.SchedulingPlanSpec`, `generator.MemoryHandlerSpec`, `memory.TensorMemoryTest`, `memory.ParameterMemorySpec`, `memory.MemoryPipeliningSpec` | 8.9 |
| `stream-uart` | `fpga.UartSpec`, `fpga.InputQuantizerSpec`, `fpga.TensorUartBridgeSpec`, `top.InferenceCyclesSpec`, `testutil.ReferenceSourceSpec`, `testutil.SimulationBackendSpec`, `testutil.TensorTransferSpec` | Unknown; 1.6 for 1/7 suites |
| `execution` | `model.TensorViewSpec`, `generator.SharedConvSpec`, `generator.StoredConvSpec`, `model.MemoryHandlerOperatorsSpec`, `model.QuantizationTransitionSpec`, `model.SequentialExecutionSpec` | Unknown; 3.6 for 4/6 suites |
| `parallel-execution` | `model.ParallelExecutionSpec`, `model.ParallelLinearSpec` | 17.3 |
| `parallel-conv` | `model.ParallelConvSpec` | 5.6 |
| `residual-dispatch` | `generator.BankedReadDispatcherSpec`, `generator.BankedSkipDispatcherSpec`, `generator.BankedMetadataCapacitySpec`, `generator.SkipMemorySpec`, `model.ResidualSchedulingPlanSpec`, `model.ResidualExecutionSpec`, `model.BankedResidualSpec` | Unknown; 3.0 for 4/7 suites |
| `banked-low-p` | `memory.BankedActivationMemorySpec`, `memory.BankedActivationMemoryP1P2Spec`, `memory.BankedActivationMemoryP4Spec`, `memory.BankedActivationMemoryP8Spec` | 3.6 (64 cases) |
| `banked-p16` | `memory.BankedActivationMemoryP16Spec` | 5.4 (18 cases) |
| `banked-p32-single` | `memory.BankedActivationMemoryP32SinglePortSpec` | 8.3 (8 cases) |
| `banked-p32-dual` | `memory.BankedActivationMemoryP32DualPortSpec` | 7.7 (9 cases) |

Times sum the latest retained successful local JUnit `time` values per suite
under `build/`, including reports from `build/analysis/o3-conv-address-dsp/`
and `build/timing-investigation/`. These reports span revisions/configurations;
they guide initial grouping, not hosted-runtime predictions. Banked-group times
sum the corresponding cases from the old 99-case report (1497.642 seconds),
using the existing registration predicates; they exclude the extra JVM starts.
Unavailable reports are explicit above. Toolchain setup, fixture download,
Scala compilation and sbt/JVM startup add time. Hosted jobs target roughly
20–45 minutes, subject to measurement and rebalancing after the first run.
The linked failing hosted job's logs also returned 404.

`ci.run_scala` starts **one sbt session per invocation**. `ciCheckDiscovery`
first compiles/discovers suites, then invokes the Python inventory guard before
the queued `testOnly` commands can run. Compiled classes stay available for all
suites in that job. Each suite still gets a fresh forked JVM and the same
success/failure artifact lifecycle described below. Jobs share only the existing
dependency/toolchain caches and fixture download; simulator directories and
compiled project outputs are not cached or shared between jobs. Cold caches
therefore repeat setup/compilation across runners, a cost of the isolation.

Local entry points (from the repository root):

```bash
python -m ci.run_scala --list                 # Exact group membership, no sbt
python -m ci.run_scala banked-p32-dual        # One independently runnable group
python -m ci.run_scala unit                   # All non-model groups, one session
python -m ci.run_scala all                    # Also model, using --model/--source
```

`all` uses one chosen model configuration; the five CI model configurations are
still reproduced by the separate commands below. Local aggregates stop at the
first failing suite. The hosted matrix lets other groups finish. Existing
Make/sbt entry points remain available.

Runner and workflow regression tests exercise every named group and both local
aggregates with a simulated sbt process, exact command ordering, real JUnit
validation and real cleanup. They also check matrix/inventory agreement,
discovery drift, failure retention, shell pipeline status and aggregate failure
on skipped/cancelled/failed dependencies. They do not establish Scala compilation
or native simulation results: sbt and Verilator are unavailable in this editing
environment. Hosted timing, cold-cache cost and per-group disk peaks remain
pending. Existing per-fixture/per-suite cleanup already bounds retained simulator
files; runner isolation additionally separates whole-filesystem consumption and
limits each job's workload. A single expensive fixture or suite can still exhaust
its runner, and failure diagnostics may remain large. Use uploaded JUnit and
`disk-usage.jsonl` to rebalance from measured evidence.

## Artifacts without model training

The fixtures job generates all required artifacts with `python -m ci.generate_models`, using NumPy/ONNX graph construction and the production extractor. No checkpoints, local model artifacts, datasets, network dataset downloads or training commands are used for hardware fixtures. The produced archive is uploaded once and downloaded into each hardware job; numerical reports and JUnit results are retained separately.

Four fixtures are provisioned under `src/test/resources/models/` locations:

- `simple_mnist_int8`: a synthetic 28×28 Conv/Flatten/Linear planner fixture with ten outputs; it is not the trained production model.
- `tiny_conv_int8`: 4×4 input, one 2×2 filter, bias and stored requantized results.
- `shared_conv_int8`: two convolution layers with different shapes/stride/padding for shared traversal and restart checks.
- `channel_address_int8`: two output channels exercising spacing 16 and gaps in physical writes.

Two separate models under `artifacts/ci_*` drive hardware node/model verification. `ci_chain_int8` covers Conv, fused ReLU, MaxPool, Flatten, an explicit quantization transition, Reshape, Linear, Tanh and Softmax. `ci_softmax_int8` isolates the documented reciprocal-scale approximation. Fixture coefficients/scales are explicit and deterministic; the generator does not modify production model definitions. Fixture-generation tests compare complete generated file contents across fresh temporary directories.

References are generated with seed 42 and two vectors at requantization F=32 and Softmax F=24. The integer chain runs at P=1/2/4; other model selections run at P=1. Both reference directories use the original ONNX graph with `ORT_DISABLE_ALL` for the semantic oracle. Before simulation, `ci.check_references` checks manifests, artifact/parameter hashes, source/mode/precision/seed, nonempty input/output files for every expanded node, and identical inputs across modes. Missing node vectors fail the Scala suite directly.

Integer references remain the primary exact hardware test. The chain also passes exact ONNX output verification. The separate Softmax fixture runs hardware against integer references; both integer and ONNX software outputs are compared element by element with the reviewed arrays in ci/check_references.py. Expected differences are two elements in vector 0 and one in vector 1, each one unit. A change anywhere in either output fails; there is no tolerance, blanket expected-failure flag or `continue-on-error`. The Python report prints both arrays so the approximation remains visible.

CI and ordinary Scala node/model verification now share
`verification.reference.provenance`. Generated manifests must contain v2
artifact identities, explicit indices and model/node HEX hashes. Both reference
sources pass strict validation before CI compares their outputs; CI has no
legacy opt-in. This identity check does not replace the reviewed numerical
difference policy. See [provenance and legacy compatibility](testing.md#provenance-preflight-and-legacy-compatibility).

## Toolchain and simulator

Composite actions share setup logic and cache sbt, pip downloads and the Verilator installation. CI uses Ubuntu 24.04, Java 17, project-pinned sbt/Scala/Chisel/ChiselTest, Python 3.12 and Verilator 5.044 with Clang. ci/requirements.txt pins the numerical oracle versions; ci/training-requirements.txt pins CPU PyTorch/torchvision for Python training-functionality tests. Runtime/transitive packages are checked with `pip check` and recorded by `pip freeze`.

Every Chisel CI suite selects Verilator explicitly through the shared selector, including callers without a backend annotation. Separate C++ compilation (`VM_PARALLEL_BUILDS=1`), splitting at 5000 operations and one compiler job remain enabled. SimulationBackendSpec supplies a conflicting splitting request and checks the effective flags, separate objects, registered hardware behavior and native context/job limits. Scala suites execute serially to avoid shared pseudo-random state and simulator-directory races. The existing fixed-seed random helper remains unchanged.

Python's training-functionality tests intentionally execute a tiny QAT epoch using nine synthetic samples for supported training tasks and export to temporary directories. They validate training code; they do not train hardware fixtures or download MNIST. Obsolete FP32/`--qat` switches and automatic resource-mirroring assumptions in tests were updated to the current QAT-only API and extractor boundaries. Compatibility entry points and rejection of non-QAT manifests remain tested.

## Simulator artifact lifecycle and disk diagnostics

`ci.run_scala` queues a `testOnly` / `ciCompleteSuite` pair for every selected suite in one sbt session. Each suite runs in its own forked test JVM. Only after that JVM exits successfully does the completion task validate and archive its JUnit report, measure storage, and delete `test_run_dir/` and the explicit `build/simulator-regression/` target. This includes nested custom test targets, generated RTL/FIRRTL, waveforms, C++, both PCH files, objects, archives and JNA simulator-library copies. No current suite enables ChiselTest's opt-in simulation cache; repeated simulations already recreate their native object directories. sbt classes, dependency/toolchain caches, model artifacts and strict references remain outside cleanup.

All `BankedActivationMemory*Spec` suites additionally retire each default simulator target after its serial ScalaTest fixture unwinds, enabled only by CI's `nn2hl.ciResults` property. ChiselTest 0.6.2 finishes the simulator and closes its JNA library on both normal execution and test-body exceptions; coverage collection and assertions inspecting generated files complete before fixture retirement. A passing fixture deletes only its own `test_run_dir/<sanitized-test-name>` directory. A failed, canceled or pending fixture retains sources, annotations, logs, waveforms and simulator libraries, removing only rebuildable `.gch`, `.pch`, `.o` and `.a` files. Nonfatal exceptions use the same retention policy; cleanup errors cannot replace the original failure. Fatal VM errors or interruptions retain everything. Existing targets and symlinked targets are rejected to protect earlier evidence. Explicit structural RTL targets under `build/banked-activation/rtl/` are unchanged.

Fixture boundaries append measurements before and after cleanup to the existing `disk-usage.jsonl`; the 30-second monitor continues to sample active builds. Boundary measurements capture retained configuration footprints even when a test completes between monitor samples, but neither measurement establishes an exact transient compiler peak. Other suites keep the existing suite-level lifecycle. Direct sbt/Make runs without CI properties retain their outputs.

For these disposable CI builds, the forked JVM receives `CCACHE_SLOPPINESS=` to override Verilator's `pch_defines,time_macros` opt-in. Reusing a cached Clang PCH after deleting its original directory produced an absolute-header-path failure during validation. Strict ccache checks skip PCH-related entries while preserving non-PCH object caching (including Verilator runtime objects) and existing cache contents; PCH generation/use itself remains enabled. See [ccache's PCH requirements](https://ccache.dev/manual/4.12.1.html#_precompiled_headers).

A failed or incomplete suite stops the sbt command queue. Once the synchronous sbt process exits, the Python runner archives remaining JUnit reports and prunes rebuildable `.gch`, `.pch`, `.o` and `.a` files from both simulator roots, including suites without fixture cleanup. Earlier successful reports are already archived; failed sources, logs, simulator libraries and waveforms remain. `--retain-failed-artifacts` disables failed-fixture and failed-run pruning to retain complete native builds. Interruptions bypass failed-run pruning because a simulator child may still be active. The workflow uploads these diagnostics separately, excluding reproducible PCH/object/archive bulk. Logs and per-invocation reports remain under `build/ci-results/`. Before retrying locally, move existing simulator output aside; the runner refuses to delete evidence from an earlier run. A lock rejects overlapping CI runners; direct sbt commands still require exclusive use of the checkout.

The workflow reports filesystem bytes and inodes before testing and always records a final simulator snapshot, including on failure. `disk-usage.jsonl` records available capacity/inodes, allocated simulation bytes by artifact category and the ten largest generated directories. Samples run every 30 seconds and at suite completion before/after cleanup, plus the opted-in fixture boundaries; these are sampled peaks, not an exact measure of transient compiler output. Console capacity diagnostics still work when disk exhaustion prevents writing their JSON file. Retention is bounded by the largest active suite, or individual fixture for `BankedActivationMemory*Spec`, plus retained failure diagnostics. Keep unrelated long-lived investigations outside the two simulator-output roots.

### Banked-memory suite partition, 2026-11-21

The original 99 registered cases now use one abstract behavior class and seven
concrete suites. Constructor predicates affect registration only. Test bodies,
assertions, seeds (`42 + p`), backend selection and pipeline settings are unchanged.
The runner's existing inventory queues each new suite independently in the same
sbt session, with a fresh test JVM and successful-suite cleanup at every boundary.
There are six additional test JVM starts, no additional sbt sessions, and no
changes to source compilation caches or Verilator options. ScalaTest name filters
(`-z`/`-t`) can select individual cases, but concrete suites allow the existing
discovery inventory and exact JUnit suite checks to cover every partition.

| Suite suffix after `memory.BankedActivationMemory` | Cases | Selection |
| --- | ---: | --- |
| `Spec` (original name) | 7 | Priority equivalence, structural checks, bank latency, scalar adapter |
| `P1P2Spec` | 23 | P=1 single-port; P=2 both modes; negative transactions |
| `P4Spec` | 18 | Both modes, negative transactions, preparation throughput, slot wraparound |
| `P8Spec` | 16 | Both modes, negative transactions, sparse classification |
| `P16Spec` | 18 | Both modes, initialization, read throughput, sparse completion/classification |
| `P32SinglePortSpec` | 8 | P=32 single-port |
| `P32DualPortSpec` | 9 | P=32 dual-port |

The smaller high-P partitions reflect their larger fabrics and capacities;
splitting P=32 by port mode isolates the reported capacity=4097 failure. These
are configuration-based groups, not measured execution-time balancing.

The complete before/after configuration inventory follows. Each row has the
same count before and after; each `(P, dual)` pair belongs to exactly one group.
`dual=false` means single-port. All four core behaviors apply to P=1 single-port
and P=2/4/8/16/32 in both modes (11 pairs).

| Behavior | Original configurations, preserved after partition | Before | After |
| --- | --- | ---: | ---: |
| Priority equivalence | depth=1/2/4/8 within one case; all heads/masks | 1 | 1 |
| Reserved initialization | (P, slots, dual)=(32,4,false), (32,4,true), (16,8,true); capacity=1025 | 3 | 3 |
| Mapping/conflicts/broadcast/FIFO | 11 pairs; capacity=max(17,P²+1), slots=4 | 11 | 11 |
| Write commits/buffer fence | 11 pairs; capacity=4P²+1, slots=2 | 11 | 11 |
| Channel spacing/reset/restart | 11 pairs; capacity=max(31,P²+1), slots=4; both reset choices, delays=0..7 | 11 | 11 |
| Empty partitions | 11 pairs; capacity=1, slots=1 | 11 | 11 |
| Write pipeline | P=2/4/8/16/32, both modes; capacity=16P, slots=4 | 10 | 10 |
| Read throughput | P=16/32, both modes, capacity=2P+1 or 4P²+1, slots=4 | 8 | 8 |
| Sparse completion | (P,dual)=(16,false), (16,true), (32,true); original active-lane-derived capacity, slots=4 | 3 | 3 |
| Sparse classification | P=8/16 single-port, capacity=257, slots=8 | 2 | 2 |
| Preparation throughput | P=4 single-port, capacity=17, slots=4 | 1 | 1 |
| Reservation wraparound | P=4 single-port, capacity=17, slots=1/8 | 2 | 2 |
| Dual-port structure | P=2/4/8, capacity=17, slots=4; P=1 rejection | 3 | 3 |
| Single-port structure | P=1/2/4/8/16, capacity=17, slots=2 within one case; invalid P=0/3/6 and fabric P=3 | 1 | 1 |
| Physical latency | ActivationBank capacity=3, width=16 | 1 | 1 |
| Scalar adapter | P=1, capacity=3; requests=(2,true), (0,true), (3,false) | 1 | 1 |
| Invalid transactions | P=1/2/4/8 single-port; read/write/duplicate/length plus duplicate-packet for P>1; capacity=17, slots=2 | 19 | 19 |
| **Total registered cases** | | **99** | **99** |

| Metric | Before | After |
| --- | --- | --- |
| Banked-memory suites/runs | 1 | 7 |
| Largest registered-case group | 99 | 23 |
| Simulator footprint | Task reports ~6.08 GiB across ~95 directories, ~2.92 GiB PCH; not remeasured | Not measured |
| Retained bytes after successful cleanup | Existing fixture/suite cleanup targets zero in simulator roots | Same policy at seven suite boundaries; not measured |
| Total runtime | No matched baseline | Not measured; six extra test JVM starts |
| Concurrent simulator builds | 1 serial build, one compiler job by default | Unchanged |
| Test failures | No new baseline run | Tests deliberately not executed at user request |

Existing fixture cleanup already bounds successful CI retention more tightly than
suite splitting alone. Do not attribute a new disk reduction to partitioning
without a matched run. Other suites' historical footprints are recorded below;
no new ranking was measured. The 30-second and boundary snapshots continue to
capture bytes, categories, largest directories and filesystem inode availability.
At edit time this checkout had 311 GiB available; `df -i` reported zero inode
totals, so local inode exhaustion cannot be assessed from that filesystem's
counters. This does not diagnose the hosted runner's earlier failure.

No tests or Scala compilation/discovery were executed for this change (`sbt` was
not available in the editing environment). Static review checked registration
partitions and unchanged test bodies; compiled discovery and runtime measurements
remain pending. From the repository root, with the documented toolchain and
deterministic fixtures installed, run:

```bash
python3 -B -m unittest discover -s tests -p 'test_ci*.py' -v
python3 -B -m ci.run_scala unit
```

The second command checks compiled discovery, runs all unit suites, validates
reports and records cleanup measurements under `build/ci-results/`. Move existing
simulator evidence aside before running it. For simulation-only selection without
CI cleanup, use `sbt -Dsimulator=verilator 'testOnly memory.BankedActivationMemory*Spec'`;
the old exact suite name now selects only the seven cross-configuration contracts.
Repeat the CI command with `--pipelining 1` to cover that mode, or append
`--retain-failed-artifacts` when complete failed native builds are needed.

### Local disk measurements, 2026-10-28

The reported Clang backend `No space left on device` at `VModelExecutor__pch.h.fast.gch` is a storage failure. Retained builds accumulate across distinct test directories: ChiselTest only replaces the directory for the simulation being rebuilt. One compiler job bounds concurrency, not this retained footprint.

On ARM64 macOS with Apple Clang 21.0.0, Java 17.0.18 and Verilator 5.044, a matched run of `controller.ConvChannelAddressSpec`, `top.InferenceCyclesSpec` and `model.ParallelExecutionSpec` passed the same 48 cases before and after cleanup. Allocated simulator storage peaked at **1786.5 MiB before** and **1197.2 MiB after**, a 33% reduction. All 44 recorded cycle/traffic/stall benchmarks matched exactly, and the P=8 view-only case passed.

The baseline's 46 retained native builds contained 92 PCH files totaling **1547.3 MiB (87%)**. C++ sources/headers used 74.8 MiB, RTL/FIRRTL 71.1 MiB, archives/JNA libraries 57.4 MiB, and objects 31.2 MiB. The largest sampled generated test directory was 51.3 MiB; individual PCHs were about 18 MiB. The cumulative number of builds, rather than one unusually large C++ file, dominates storage.

The complete corrected unit run passed **399 tests in 44 suites**. Its retired suite footprints totaled **13.17 GiB**, of which **12.02 GiB (91%)** was 742 PCH files. Other categories were archives/JNA libraries 0.35 GiB, C++ 0.28 GiB, RTL/FIRRTL 0.25 GiB, objects 0.20 GiB and waveforms 0.04 GiB. This sum measures completed suite footprints, not an observed uncleaned full-job peak. The actual corrected peak was **1443.4 MiB**, in `model.ParallelConvSpec`.

All five model invocations passed **55 additional tests**; the Python runner passed **201 tests in 16 modules**. Strict reference checks passed before/after hardware tests, and all 146 fixture/reference files retained their hashes. Simulator storage returned to zero at all **59 successful suite boundaries**. Failure-retention probes also confirmed that a failed test aborts the sbt queue before cleanup. No hardware, Scala tests, numerical expectations or provenance rules changed.

These are sampled local simulation-output measurements, not historical hosted-runner peaks or whole-filesystem/compiler-cache totals. Raw logs, JUnit and storage measurements are retained under `build/ci-disk-validation/`; the workflow now records hosted capacity and inode evidence on every run.

## Reproduce locally

Install the pinned Python dependencies and native toolchain, then run from the repository root:

```bash
python -m ci.run_python
python -m ci.generate_models
python -m ci.check_references
python -m ci.run_scala unit
python -m ci.run_scala model --model ci_chain_int8 --source integer
python -m ci.run_scala model --model ci_chain_int8 --source integer --parallelism 2
python -m ci.run_scala model --model ci_chain_int8 --source integer --parallelism 4
python -m ci.run_scala model --model ci_chain_int8 --source onnx
python -m ci.run_scala model --model ci_softmax_int8 --source integer
```

These commands create only generated fixtures, references, simulator outputs and test reports. They do not overwrite existing production-model artifacts; generated artifact names are prefixed ci_, with the four explicit test-resource fixtures isolated under src/test/resources/models/.

No existing suite is excluded. CI uses synthetic representative model data rather than retraining or assuming availability of ignored trained MNIST/other production artifacts. It does not measure training accuracy, universal ONNX equivalence, universal operator/graph coverage at any P, board/UART operation or Vivado resource/timing results. Those remain separate workflows. Cached toolchains are an optimization; every job must also work with a cold cache and network access to the pinned dependencies.

Each model invocation writes reports to `build/ci-results/model-<model>-<source>-p<P>/`, so parallelism comparisons are preserved. Complete-model stress coverage, schedule seeds and local P=1/2/4 results are documented in [functional robustness](archive/functional-robustness.md).

## Evidence and pending platform validation

[Initial local measurements](archive/ci-initial-validation.md) retain their
original fixture/revision and test counts; they are not the current inventory.
The disk-lifecycle fix has completed the local workflow-equivalent regressions
above; a hosted Ubuntu/cold-cache rerun of this change is still pending. No FPGA
implementation or physical test runs in CI.
