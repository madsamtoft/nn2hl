# Testing and reference validation

Run from repo root with the [required environment](requirements.md). Select the
smallest relevant check below; compilation, simulation, synthesis and physical
execution establish different results. Saved-model tests consume matching
[artifacts](training.md#quantization-and-artifact-identities); standalone suites
normally need no training.

## Select tests

Scala suites are under `src/test/scala/` (package names can differ from paths);
Python tests are in `tests/`, and CI orchestration is in `ci/`. Confirm selected
suites exist and execute nonzero cases.

| Change / purpose | Command | Scope |
| --- | --- | --- |
| Production Scala | `sbt compile` | Compilation only |
| Parameter ROM | `sbt -Dsimulator=verilator "testOnly memory.ParameterMemorySpec"` | Exact bank contents, partial/large depths, bank crossings, enabled one-cycle reads, output hold |
| Operators | `make test-operators` | `operators.*`, no saved model data |
| Addressing/controllers | `sbt "testOnly controller.PoolAddressSpec controller.ReadLayoutSpec operators.ParameterAddressSpec"` | Traversal/layouts/parameter addressing |
| Planner/memory | `sbt "testOnly generator.SchedulingPlanSpec generator.DirectMemoryReadSpec memory.TensorMemoryTest"` | Plans and storage contracts |
| Shared execution/chaining | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.SequentialExecutionSpec model.MemoryHandlerOperatorsSpec generator.SharedConvSpec generator.StoredConvSpec"` | Stalls, reset, layouts, stored fallback |
| Banked execution | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly memory.BankedActivationMemory*Spec generator.BankedReadDispatcherSpec controller.LaneTraversalSpec model.ParallelExecutionSpec model.ParallelLinearSpec model.ParallelConvSpec"` | Banking, lane assignment, arbitration, completion |
| Banked residuals | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly generator.BankedSkipDispatcherSpec model.BankedResidualSpec model.ResidualExecutionSpec model.ResidualSchedulingPlanSpec generator.SkipMemorySpec"` | Independent paired-request acceptance, operand alignment, different Skip layouts, projections, masks, stalls and restart; higher-P simulation is separate from routed support |
| Views/format transitions | `sbt "testOnly model.TensorViewSpec model.QuantizationTransitionSpec operators.RequantizeTest"` | Compaction/numerical boundaries |
| UART/cycles | `sbt -Dsimulator=verilator "testOnly fpga.InputQuantizerSpec fpga.UartSpec fpga.TensorUartBridgeSpec top.InferenceCyclesSpec"` | Framing, conversion, tensor + 8-byte metadata, stalls/faults/reset, repeated P=1/2/4 requests |
| Saved model | `make test-model MODEL=mnist PARALLELISM=1` | `top.ModelTopTest`, tensor interface only |
| Expanded nodes | `make test-nodes MODEL=mnist PARALLELISM=1` | Every expanded node via `generator.ModelReferenceTest` |
| Python suite | `python3 -B -m ci.run_python` | Discovered modules, no FPGA access |
| Make integration | `python3 -B -m unittest discover -s tests -p test_makefile.py -v` | Temporary trees/command stubs |
| Physical orchestration | `python3 -B -m unittest discover -s tests -p 'test_fpga*.py' -v` | Mocked UART/subprocesses, identity/recovery gates |
| Vivado integration | `python3 -B -m unittest discover -s tests -p test_vivado_integration.py -v` | Tcl scopes, identities, project reopening, cleanup/Docker stubs |
| Cleanup regression | `python3 -B -m unittest discover -s tests -p test_clean.py -v` | Disposable Git worktrees/dummy MNIST/simple-MNIST/GAN P=1/2/4 outputs; preservation, complete/idempotent/parallel reset, unsafe paths/symlinks, missing outputs, failures, scoped cleanup/previews |

Shared execution changes need controller/memory/generator suites, then model/node
P=1/2/4 comparisons on identical saved vectors; operator tests alone are insufficient.
Higher-P simulation/structure is not physical support. BlackBox tests need Verilator.
Cleanup tests need neither vendor tools nor board access and run in the Python
suite; do not reset real artifacts to test cleanup without deliberate authorization.

`ModelTopTest` validates provenance, decoded tensor lengths, exact outputs and
masks/last. It reports model/P/vector count and execution/transaction cycles;
loading/draining is bounded and detailed port diagnostics run on failure. The first
transaction includes its setup clock. `inferenceCycles` freezes before output drain;
`top.InferenceCyclesSpec` covers reset/restart/output stalls, and banked suites
cover lane stalls/cancellation. [Cycle boundaries](fpga.md#uart-response-and-execution-cycles)
are shared with production. [Historical coverage](archive/functional-robustness.md)
retains the earlier complete-model stress schedules/artifact identities.

### Saved-model sweep

Run `./test_model_sweep.sh` to discover extracted models under
`artifacts/*/model.json` and sequentially run `make test-model` across P=1/2/4/8/16/32,
`DUALPORT=false/true` and `PIPELINING=0/1`. Dual-port P=1 is recorded as skipped.
This consumes existing artifacts and strict reference manifests; missing or
mismatched references fail normally. It never trains or regenerates references.

```bash
./test_model_sweep.sh
MODELS="mnist_int8 gan_generator_int8" PARALLELISMS="1 2 4" \
    DUALPORTS="false true" PIPELININGS="0 1" ./test_model_sweep.sh TEST_VECTORS=3
```

Make assignments such as `TEST_VECTORS` or `VERILATOR_JOBS` are forwarded to each
run; the default vector count remains Make's one vector. Model selections use
exact artifact directory names. Each campaign creates a unique directory under
`logs/test_model_sweep_*`, with combined stdout/stderr and the command for each
configuration, `summary.log`, and `summary.tsv` containing status, exit code,
duration and log name. `LOG_DIR` can select a new directory explicitly; existing
directories are refused. Failures do not stop later configurations, and any
failure makes the script exit nonzero. Simulator build files remain in the usual
shared `test_run_dir/`; the sweep retains per-configuration console logs.

### Dual-port activation tests

[Bank geometry and commit semantics](architecture.md#activation-banking-and-completion)
are architectural contracts. Select dual-port storage with
`-Dnn2hl.dualPortActivation=true` or Make `DUALPORT=true`, requiring power-of-two
P>=2. `memory.BankedActivationMemory*Spec` selects all scalar and dual-port suites;
its Verilog resource and executor/model tests require `-Dsimulator=verilator`.

```bash
make test-model MODEL=mnist PARALLELISM=4 DUALPORT=true
```

The RTL cache tracks this option; default dual-port paths use `p<P>-dual/` instead
of `p<P>/`. BRAM claims need matching synthesis evidence.

## References and software oracles

### Generate a new or replaceable cohort

[verification/generate_reference.py](../verification/generate_reference.py) needs
`artifacts/<QUANT_MODEL>.onnx`, `artifacts/<QUANT_MODEL>/model.json` and all
parameters. `make reference-only` uses existing artifacts; `make reference`
trains/exports/extracts first. Both can replace the selected source's cohort:
preserve trusted/failing data before deliberate regeneration. Hashing unverified
expected outputs does not establish trust.

```bash
make reference-only MODEL=mnist TEST_VECTORS=3 REFERENCE_SEED=42
make test-model MODEL=mnist TEST_VECTORS=3 PARALLELISM=1
make test-nodes MODEL=mnist TEST_VECTORS=3 PARALLELISM=1
```

Inputs are uniformly sampled quantized integers shaped from JSON, not MNIST
accuracy samples. `REFERENCE_SEED` fixes inputs, not training.

| Entry point | Reference generation/count defaults |
| --- | --- |
| Ordinary Make generation | One vector, no seed |
| Direct Python generation | Ten vectors |
| Direct Scala model tests | Request three vectors from existing data |
| `fpga-verify` / `fpga-sweep` | Prepare absent references with ten vectors, seed 0; verify all declared vectors regardless of `TEST_VECTORS` |
| `verify-uart` | Never generates data |

Pass counts/seeds explicitly for reproduction. Physical preparation safeguards are
in [FPGA reference preparation](fpga.md#artifact-and-reference-preparation).

### Oracle selection and vector layout

| Source | Directory | Model expectation |
| --- | --- | --- |
| `REFERENCE_SOURCE=integer` (default) | `verification/vectors/<QUANT_MODEL>/` | Extracted integer graph |
| `REFERENCE_SOURCE=onnx` | `verification/vectors/onnx/<QUANT_MODEL>/` | Original ONNX final output quantized to hardware output format |

Both modes compute both final outputs and record exact differences without
rejecting generation. ONNX uses CPU with `ORT_DISABLE_ALL` to retain original
operators instead of approximate fused kernels. Use the same seed for matching
inputs across modes. Hardware compares exactly against the selected source.
**Node vectors always use integer references**, even in ONNX directories; passing
nodes does not establish ONNX intermediate equivalence.
Isolated Add tests read the primary operand from the Add node's saved input and
the Skip operand from its producer's saved output (or the model input when it is
the named source). Both files pass the existing strict cohort validation. Add
runs one production arithmetic core per lane, with the selected operand pipeline;
its node cycle count measures this paired stream. Full-model and residual suites
separately verify A/B and Skip memory ownership and scheduling.

A cohort contains canonical `input_000.hex`/`output_000.hex` pairs, subsequent
indices, `nodes/<sanitized-expanded-node>/input_000.hex` and corresponding outputs,
plus `reference.json`. HEX is flattened C-order two's-complement, commonly two
digits for INT8/eight for INT32; shape/width comes from metadata, not text length.
Conv/Linear postprocessing has separate accumulator/activation/requantization nodes.

Schema v2 binds model/ONNX/parameters and all model/node HEX by SHA256; it records
source, shapes/quantization, output names, precision, seed, software versions and
`test_indices`. Generation retains `.reference-in-progress` until success, prunes
stale generated pairs/node directories and atomically replaces the manifest.
Interrupted cohorts are invalid.

## Provenance preflight and legacy compatibility

[verification.reference.provenance](../verification/reference/provenance.py) is
shared by Scala model/node tests, CI and physical verification. Strict checks cover:

- Model/source identity, integer node origin, artifact/parameter hashes and exact
  parameter filenames.
- V2 I/O shapes, quantization/output identities against JSON, numerical precision
  and original-operator ONNX policy.
- Positive cohort size, explicit consecutive indices, exact complete model/node
  file sets, unique sanitized node directories and all vector hashes. Missing,
  empty, stale, aliased or modified data fails. Equal payloads at legitimate
  distinct indices are allowed.

Requesting K of N uses `0..K-1` for `0 < K <= N`, but the **entire declared cohort**
must validate. Physical verification uses all declared indices. Each preflight
hashes a resolved path once; no persistent trust cache exists. Scala validates
lengths before simulation and invokes the standard-library Python validator with
a 60-second bound; override with `-Dnn2hl.referencePython=/path/to/python`.

Read-only check of an existing one-vector MNIST cohort:

```bash
python3 -B -m verification.reference.provenance --model mnist_int8 --source integer --tests 1
```

Strict is default. Only intentional historical simulation comparisons may select
`LEGACY_REFERENCES=true`, `-Dnn2hl.legacyReferences=true`, or validator
`--allow-legacy`. They print `UNVERIFIED legacy compatibility`/missing guarantees
and still enforce available identities/layouts. Contradictions, incomplete v2,
unsupported versions and in-progress markers cannot be bypassed. Manifest-free
integer compatibility requires exactly the requested canonical cohort; legacy
ONNX requires source/artifact/parameter/precision/policy identities and never
substitutes an integer directory. CI/physical verification have no legacy opt-in.

Hashes establish manifest consistency, not authenticity/arithmetic correctness.
Keep data immutable: simulation preflight is a snapshot; the physical runner
revalidates before each transaction. [Historical cohorts](archive/reference-provenance-migration.md)
do not establish identity with today's artifacts.

## Numerical comparison and failures

Node/model assertions use exact integers without tolerance. Preserve inputs,
expectations, manifest, parameters, precision, revision and logs before changes.
Distinguish missing data, native compilation, timeout and numerical failures.

Find the first failing expanded node with `test-nodes`. If nodes pass but the
model fails, inspect layout/scheduling/ownership. Check widths, overflow,
scale/zero point, rounding/saturation and accepted packets; never weaken unexplained
assertions. The [mismatch skill](../.agents/skills/debug-reference-mismatch/SKILL.md)
provides the debugging sequence, and [arithmetic limits](architecture.md#quantization-and-numerical-limits)
explain known approximations.

Integer references mirror hardware assumptions, not independent ONNX equivalence.
Bias/Softmax approximations and constant rounding can differ at shared precision.
[MNIST observations](archive/mnist-numerical-validation.md) are sampled baselines;
no current command measures model quality or proves exhaustive correctness.

## Simulator and host resources

### Backend and verification flags

Make defaults to `SIMULATOR=verilator`; direct helper-based sbt defaults to Treadle.
Pass `-Dsimulator=verilator` for BlackBoxes. `build.sbt` forwards model/count/P/
source/precision/verification properties to forked JVMs. `test-model`, `test-nodes`
and `test-operators` enable `nn2hl.verify`: extra verification logic, not test
selection or expectation generation.

### Profiling and cycle measurements

`-Dnn2hl.profile=true` separately enables stage/lane/parameter/delivery counters,
telemetry ports and printfs, including stage-configuration messages:

```bash
sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 -Dtests=1 -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true "testOnly top.ModelTopTest"
```

Both test/production run JVMs receive the property; keep it fixed through
elaboration. Diagnostic harnesses can use `config.Profiling.withEnabled(true)`.
With profiling off, its counters/adders/printfs are absent before FIRRTL
optimization even with verification assertions on; `ModelTop.inferenceCycles`
remains. Buffered Conv `waitTraffic`/`parameterTraffic` use `Profiling.enabled` like their
wrapper. `model.ParallelConvSpec` case "gate buffered Conv telemetry independently
of verification" checks all four flag combinations and pre-FIRRTL absence.
Strict preflight is quiet on success, retains failure reports, and still warns
for legacy compatibility.

### Native compiler memory and concurrency

[Test / parallelExecution](../build.sbt) is false; tests fork with 4 GiB heap.
Root test/verify/coverage recipes serialize under `make -j`. Run independent sbt
commands one at a time per checkout; there is no interprocess test lock.
`PARALLELISM` controls hardware lanes, not host concurrency.

[SimulationBackend](../src/test/scala/testutil/SimulationBackend.scala) uses
Verilator 5.044 ordinary C++ splitting with ChiselTest 0.6.2:

| Setting | Behavior |
| --- | --- |
| `VERILATOR_OUTPUT_SPLIT=5000` / `-DverilatorOutputSplit=5000` | Sets `--output-split` and `--output-split-cfuncs` operation/statement thresholds, not bytes; zero retains existing source/function boundaries. Tracing is unchanged; default trace splitting follows source threshold unless overridden by a suite |
| `VM_PARALLEL_BUILDS=1` via forked-test `MAKEFLAGS` | Compile C++ files independently even below split threshold; archive ordinary objects in `__ALL.a`, without compiling `__ALL.cpp` |
| `VERILATOR_JOBS=1` / `-DverilatorJobs=1` | `build.sbt` sets forked Verilator JVM `-XX:ActiveProcessorCount`, supplying ChiselTest's hardcoded `make -j Runtime.availableProcessors`. Also limits that JVM's perceived CPUs; Treadle is unchanged. `--build-jobs` alone cannot control the separate make |
| `--threads 1` plus test C++ context header | Set `threads(1)` before model construction to prevent accumulating host-sized pools; simulation threads, compiler jobs and hardware lanes are independent |

Defaults favor lower peak memory. To trade memory for compile speed:

```bash
make test-model MODEL=simple_mnist PARALLELISM=1 VERILATOR_JOBS=2
```

These controls change neither RTL nor assertions. Separate compilation with forced
headers/PCH is verified on Apple Clang; Actions uses Clang and the same pinned
Verilator. GCC's former forced-header/PCH conflict is not validated by Clang checks.
`testutil.SimulationBackendSpec` checks native execution, separate objects, no
aggregate source, job count/context count; `testutil.TensorTransferSpec` checks
bounded progress. [Historical resource evidence](archive/scala-test-investigation.md)
and [compilation measurements](verilator-compilation.md#repeated-builds-correctness-and-selected-defaults)
retain default-selection tradeoffs for the saved P=1 model, not larger-model limits.

### Repeated builds and CI artifact retention

Model tests do not request ChiselTest's opt-in simulation cache. ChiselTest deletes
the object directory before Verilation, so repeated tests rebuild native code.
A no-op make is not a repeated model test. Compare fresh objects under identical
compiler-cache policy.

[CI](ci.md#simulator-artifact-lifecycle-and-disk-diagnostics) archives successful
suite reports, then removes simulator outputs after the forked JVM exits; failed
builds remain. Direct sbt/Make retains outputs. CI requires initially empty
`test_run_dir/` and `build/simulator-regression/`; preserve earlier failures elsewhere.

## Broader checks and command side effects

| Command | Preparation / side effects |
| --- | --- |
| `test-single`, `verify` | Validate training name, then `reference`, `test-model`, `test-nodes` |
| `test` | `test-single`, except `MODEL=all` selects `test-all`: operators then retraining/testing each configured model |
| `verify-model`, `verify-nodes` | Regenerate via `reference`, then the selected test |
| `coverage` | sbt clean, all tests, coverage reporting |
| `sbt test` | Needs prepared model-dependent data |
| `make all` | Can repeat preparation under parallel Make; prefer explicit commands |
| `make clean` / `clean-all` | Remove generated artifacts, vectors, test resources, RTL, Scala/simulator/Vivado outputs and campaigns under `build/`; preserve tracked fixtures/READMEs. `clean-all` also removes datasets |

Cleanup ownership/custom-path limits are in [development](development.md#cleanup-ownership).
Preserve evidence first and run cleanup separately from active builds/campaigns.
Physical verification is a separate [FPGA workflow](fpga.md#smoke-test-and-limits).

[CI fixtures](ci.md) use synthetic data without training production models and
check compiled suite inventory, nonempty JUnit and every expanded node. The
Python runner rejects skips/expected failures; training tests use tiny temporary
synthetic data without MNIST downloads. Setup needs training and CI dependencies,
including pyserial/PyYAML.

### Raw-input simulation and wrapper synthesis

`fpga.InputQuantizerSpec` tests all 256 conversions for three disposable calibrated
QAT exports, exact byte encoding, stalls/reset and integer-model P=1/2/4 comparisons;
it never replaces saved models. For an original MNIST sample on the saved classifier,
generate a new paired sample with `scripts.generate_digits`, then run:

```bash
NN2HL_RAW_SAMPLES=build/uart-mnist-digit5 sbt -Dsimulator=verilator \
  "testOnly fpga.InputQuantizerSpec"
```

Exhaustive three-classifier cases still run; integration uses the first validated
paired sample and compares input quantization and integer output. This is simulation
without UART hardware/programming. `fpga.TensorUartBridgeSpec` separately covers
serial conversion/framing/metadata.

Wrapper-only synthesis preparation using existing artifacts:

```bash
sbt "Test / runMain fpga.InputQuantizerSynthesis mnist_int8 build/new-wrapper-comparison"
```

This emits matching P=1, 784-input/10-output UART wrappers with/without the selected
model's table. Synthesize each `TensorUartBridge.sv` for `xc7a200tfbv484-2`, with
10 ns `clock`, and compare utilization/input paths. It neither elaborates `ModelTop`,
routes a board design nor programs a device.
