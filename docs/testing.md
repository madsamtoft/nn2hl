# Testing and reference validation

Cleanup regression checks use disposable Git worktrees, dummy generated outputs
for MNIST/simple MNIST/GAN and P=1/2/4, and no vendor tools or board access:

```bash
python3 -B -m unittest discover -s tests -p test_clean.py -v
```

They cover preservation, complete/idempotent/parallel reset, unsafe overrides,
symlinks, missing outputs, failure propagation, scoped FPGA cleanup and previews.
The full Python suite discovers them automatically. See
[cleanup ownership](development.md#cleanup-ownership). Do not reset real artifacts
to test cleanup unless deliberately authorized.

Activation storage optionally uses P/2 true dual-port banks per ping-pong
buffer, selected by `-Dnn2hl.dualPortActivation=true` during elaboration or model
simulation. The default uses P scalar banks per buffer. The option requires
power-of-two P>=2; it does not replicate tensors. Each lane half uses a separate
port of each shared bank. P=8 therefore has eight scalar banks or four dual-port
banks per buffer, with no implied physical-board support. `memory.BankedActivationMemorySpec` tests both
layouts, using Verilator for the dual-port Verilog resource. For executor and
saved-model tests, pass `-Dsimulator=verilator` as well. Make commands accept
`DUALPORT=true` with `PARALLELISM>=2` and track the setting in the RTL cache.
For example, `make test-model MODEL=mnist PARALLELISM=4 DUALPORT=true` selects
the dual-port layout. Default dual-port RTL/build paths use `p<P>-dual/`,
separate from scalar `p<P>/` paths, to retain synthesis comparisons. BRAM counts depend on tensor capacity and width and must come
from matching synthesis reports.

Run from repo root with the [required environment](requirements.md). Choose the
smallest relevant check; compilation, simulation, synthesis and physical execution
are different evidence. Artifacts and references come from [training](training.md).

## Select tests

| Change / purpose | Command | Scope |
| --- | --- | --- |
| Production Scala compile | `sbt compile` | Compilation only, no RTL/FPGA build |
| Parameter ROM storage | `sbt -Dsimulator=verilator "testOnly memory.ParameterMemorySpec"` | Exact bank contents, large/partial depths, bank crossings, one-cycle enabled reads and output hold |
| Operators | `make test-operators` | `operators.*`; no training or saved model data |
| Addressing/controllers | `sbt "testOnly controller.PoolAddressSpec controller.ReadLayoutSpec operators.ParameterAddressSpec"` | Traversal, layouts and parameter-read cases |
| Planner/memory connection | `sbt "testOnly generator.ExecutionPlanSpec generator.DirectMemoryReadSpec memory.TensorMemoryTest"` | Planning and storage contracts |
| Chaining/shared execution | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.SequentialExecutionSpec model.MemoryHandlerOperatorsSpec generator.SharedConvSpec generator.StoredConvSpec"` | Stalls, resets, layouts and stored fallback |
| Banked execution | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly memory.BankedActivationMemorySpec generator.BankedReadDispatcherSpec controller.LaneTraversalSpec model.ParallelExecutionSpec model.ParallelLinearSpec model.ParallelConvSpec"` | Lane assignment, banking, arbitration and completion |
| Views/format transitions | `sbt "testOnly model.TensorViewSpec model.QuantizationTransitionSpec operators.RequantizeTest"` | View/compaction and numerical boundaries |
| Production UART/cycles | `sbt -Dsimulator=verilator "testOnly fpga.InputQuantizerSpec fpga.UartSpec fpga.TensorUartBridgeSpec top.InferenceCyclesSpec"` | Framing, tensor + 8-byte metadata ordering, counter lifecycle, backpressure, faults/reset, repeated requests at P=1/2/4 |
| Complete model | `make test-model MODEL=mnist PARALLELISM=1` | Saved-vector `top.ModelTopTest`; tensors, not UART |
| Expanded model nodes | `make test-nodes MODEL=mnist PARALLELISM=1` | Every expanded node via `generator.ModelReferenceTest` |
| Python suite | `python3 -B -m ci.run_python` | All discovered test modules; no FPGA access |
| Make integration | `python3 -B -m unittest discover -s tests -p test_makefile.py -v` | Temporary trees and command stubs |
| Physical orchestration | `python3 -B -m unittest discover -s tests -p 'test_fpga*.py' -v` | Mocked UART/subprocesses, failure/recovery and identity gates |
| Vivado project integration | `python3 -B -m unittest discover -s tests -p test_vivado_integration.py -v` | Content identities, Tcl constraints/scopes, project reopening, cleanup and Docker stubs |

Standalone suites normally need no training. For shared execution changes,
operator tests alone are insufficient: include affected controller/memory/generator
suites, then model/node comparisons at P=1/2/4 on identical saved vectors.
[Architecture](architecture.md) distinguishes higher-P simulation/structure from
physical support. BlackBox-dependent tests need Verilator.

`ModelTopTest` validates strict reference provenance, tensor lengths, exact
outputs and masks/last. It reports model/P/vector count and each vector's hardware
execution and total transaction cycles. Loading/draining are bounded; detailed
port state is evaluated only on failure. The initial setup clock is included in
the first transaction, while `inferenceCycles` freezes at execution completion
before output drain. Counter reset/restart and output-stall semantics are covered
by `top.InferenceCyclesSpec`; lane stalls and cancellation by the focused banked
execution suites. [Historical coverage](archive/functional-robustness.md) records
the earlier complete-model stress schedules and their original artifacts.

## References and software oracles

The generator is [verification/generate_reference.py](../verification/generate_reference.py).
It needs `artifacts/<QUANT_MODEL>.onnx`, `artifacts/<QUANT_MODEL>/model.json` and
all parameter files. `make reference-only` generates from existing artifacts;
`make reference` trains/exports/extracts first. Both can replace the selected
source's cohort: preserve trusted or failing data before deliberate regeneration.
Do not manufacture trust by simply hashing old, unverified expected outputs.

For a new or explicitly replaceable dataset:

```bash
make reference-only MODEL=mnist TEST_VECTORS=3 REFERENCE_SEED=42
make test-model MODEL=mnist TEST_VECTORS=3 PARALLELISM=1
make test-nodes MODEL=mnist TEST_VECTORS=3 PARALLELISM=1
```

Inputs are uniformly sampled quantized integers shaped from JSON, not MNIST
accuracy samples. `REFERENCE_SEED` fixes reference inputs, not model training.
Ordinary Make generation defaults to one vector and no seed; direct Python
defaults to ten, direct Scala model tests to three. Physical `fpga-verify` and
`fpga-sweep` prepare absent references with ten vectors and seed 0 by default,
then verify all existing vectors regardless of `TEST_VECTORS`. `verify-uart`
never generates data. Pass generation counts/seeds explicitly when reproducing a run.

| Source | Directory | Model expectation |
| --- | --- | --- |
| `REFERENCE_SOURCE=integer` (default) | `verification/vectors/<QUANT_MODEL>/` | Extracted integer graph |
| `REFERENCE_SOURCE=onnx` | `verification/vectors/onnx/<QUANT_MODEL>/` | Original ONNX final output, quantized to the hardware output format |

Both generation modes compute both final outputs and record exact differences.
The ONNX oracle uses the CPU provider with `ORT_DISABLE_ALL` to retain original
operators instead of approximate fused kernels. Use the same seed for matching
inputs across modes. Generation reports differences but does not reject them;
hardware comparison remains exact against its selected source. **Node vectors
are always integer references**, including in ONNX directories. Passing nodes
therefore does not establish ONNX intermediate equivalence.

Each cohort contains `input_000.hex`, `output_000.hex`, subsequent canonical
indices, `nodes/<sanitized-expanded-node>/input_000.hex` and corresponding outputs,
plus `reference.json`. Each HEX line is a flattened C-order two's-complement
value. INT8 commonly uses two digits and INT32 eight; semantic shape/width comes
from model metadata, not filename or character count. Conv/Linear postprocessing
expands into separate accumulator, activation and requantization references.

The schema-v2 manifest binds model/ONNX/parameters and every model/node HEX file
by SHA256; it records source, shape/quantization, output names, precision, seed,
software versions and explicit `test_indices`. Generation leaves
`.reference-in-progress` until success, prunes stale generated pairs/node
directories and replaces the manifest atomically. Interrupted cohorts are invalid.

## Provenance preflight and legacy compatibility

[verification.reference.provenance](../verification/reference/provenance.py) is
shared by ordinary Scala model/node tests, CI and physical verification. Strict
validation checks:

- Model/source identity, integer node origin, artifact/parameter hashes and the
  exact parameter filename set.
- V2 I/O shapes, quantization and output tensor identities against model JSON.
- Requantization/Softmax precision and original-operator ONNX policy.
- Positive cohort size, explicit consecutive indices, complete exact model/node
  file sets, unique sanitized node directories and all vector hashes. Missing,
  empty, stale, aliased or modified data fails; duplicate payload values at
  different legitimate indices are allowed.

A request for K of N vectors uses `0..K-1` when `0 < K <= N`; the **entire declared
cohort** must remain valid. Physical verification selects all declared indices.
Each preflight hashes a resolved path once, with no persistent trust cache.
Scala decodes and validates tensor lengths before simulation and calls the
standard-library Python validator with a 60-second bound. Override its interpreter
with `-Dnn2hl.referencePython=/path/to/python` if needed.

Read-only strict check for an existing one-vector MNIST dataset:

```bash
python3 -B -m verification.reference.provenance --model mnist_int8 --source integer --tests 1
```

Strict is the default. Only intentional historical **simulation** comparisons
may use Make `LEGACY_REFERENCES=true`, sbt
`-Dnn2hl.legacyReferences=true`, or validator `--allow-legacy`. These report
`UNVERIFIED legacy compatibility` and missing guarantees while still checking
all available identities and exact layouts. Contradictions, incomplete v2
manifests, unsupported versions and in-progress markers cannot be bypassed.
Manifest-free integer compatibility requires exactly the requested canonical
cohort. Legacy ONNX still requires explicit source/artifact/parameter/precision/
policy identities; an integer directory is never substituted for ONNX data.
CI and the physical runner have no legacy opt-in.

Hashes prove consistency with a manifest, not authenticity or arithmetic
correctness. Keep data immutable during tests; simulation preflight is a snapshot.
The physical runner revalidates before each transaction. Historical cohorts in
[the provenance audit](archive/reference-provenance-migration.md) are not evidence
that today's saved artifacts share their identities.

## Numerical comparison and failures

Node/model assertions use exact integers, with no tolerance. Preserve inputs,
expectations, manifest, parameters, precision, source revision and logs before
changing anything. Missing artifacts, native compile failures, timeouts and
numerical mismatches are different failures.

Find the first failing expanded node with `test-nodes`; if nodes pass and the
model fails, inspect layout, scheduling and ownership. Check semantic widths,
overflow, scale/zero point, rounding/saturation and accepted valid/ready beats.
Never weaken assertions to accommodate an unexplained difference. See
[arithmetic limitations](architecture.md#quantization-and-numerical-limits) and
the [mismatch skill](../.agents/skills/debug-reference-mismatch/SKILL.md).

Integer references mirror hardware assumptions and are not an independent proof
of ONNX equivalence. Existing bias/Softmax approximations and constant-rounding
differences can matter even at shared precision. Original sampled numerical
baselines remain in [MNIST numerical validation](archive/mnist-numerical-validation.md).
No current command measures model quality or proves exhaustive correctness.

## Simulator and host resources

Make defaults to `SIMULATOR=verilator`; direct helper-based sbt tests default to
Treadle. Pass `-Dsimulator=verilator` explicitly when required. `build.sbt` forwards
model/count/P/source/precision/verification properties into forked JVMs.
`test-model`, `test-nodes` and `test-operators` enable `nn2hl.verify`; it adds
verification logic without selecting tests or generating expectations.

Detailed internal profiling is independent and disabled by default. Explicitly
set `-Dnn2hl.profile=true` in sbt to elaborate stage/lane/parameter/delivery
counters, telemetry ports and printfs, including stage configuration messages:

```bash
sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 -Dtests=1 -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true "testOnly top.ModelTopTest"
```

Buffered Conv's `waitTraffic` and `parameterTraffic` ports use the same
`Profiling.enabled` gate as their wrapper, independently of `nn2hl.verify`.
The focused `model.ParallelConvSpec` case named "gate buffered Conv telemetry
independently of verification" checks all four combinations, including absence
of profiling ports and measurement logic before FIRRTL optimization.

Both test and production run JVMs receive this property. Keep it fixed for the
whole elaboration; diagnostic test harnesses can scope it with
`config.Profiling.withEnabled(true)`. With profiling disabled, those counters,
adders and printfs are absent before FIRRTL optimization, even with verification
assertions enabled. The `ModelTop.inferenceCycles` counter is always retained.
Strict preflight success is quiet; failures retain the validation report, and
legacy compatibility still prints its missing-guarantee warning.

[Test / parallelExecution](../build.sbt) is false, tests fork with a 4 GiB heap,
and root test/verify/coverage recipes serialize under `make -j`. `PARALLELISM`
selects hardware lanes, not host concurrency. Run independent sbt commands one
at a time in a checkout; this is not an interprocess test lock.

[SimulationBackend](../src/test/scala/testutil/SimulationBackend.scala) uses
Verilator 5.044's ordinary C++ output splitting with ChiselTest 0.6.2:

- `VERILATOR_OUTPUT_SPLIT=5000` (`-DverilatorOutputSplit=5000` with direct sbt)
  sets both `--output-split` and `--output-split-cfuncs`. This statement/operation
  threshold is not a byte limit. Zero retains Verilator's existing source/function
  boundaries. Tracing is unchanged; Verilator defaults its trace-function split
  threshold to the source threshold unless a suite explicitly sets it.
- Forked Verilator tests receive `VM_PARALLEL_BUILDS=1` through `MAKEFLAGS`, so
  generated C++ files compile independently even below the splitting threshold.
  `__ALL.a` remains the ordinary object archive; `__ALL.cpp` is no longer compiled.
- `VERILATOR_JOBS=1` (`-DverilatorJobs=1`) bounds native compilation. ChiselTest
  hardcodes `make -j Runtime.availableProcessors`; [build.sbt](../build.sbt) sets
  `-XX:ActiveProcessorCount` on the forked Verilator test JVM to supply this count.
  This also limits the JVM's perceived CPUs; it leaves Treadle's JVM unchanged.
  Verilator's `--build-jobs` alone would not affect ChiselTest's separate make call.
- `--threads 1` plus the test-only C++ context header sets `threads(1)` before
  model construction, preventing unused host-sized context pools accumulating
  across simulations. Simulation threads, compiler jobs and hardware lanes are
  separate controls.

The default favors lower peak memory. To trade memory for faster compilation, use:

```bash
make test-model MODEL=simple_mnist PARALLELISM=1 VERILATOR_JOBS=2
```

These settings do not alter RTL or assertions. Separate compilation with the
existing forced headers and generated PCH is verified on local Apple Clang;
GitHub Actions configures Verilator with Clang and the same pinned version.
The former aggregate workaround addressed GCC's forced-header/PCH conflict;
GCC is not validated by the Clang checks. `testutil.SimulationBackendSpec` checks
native execution, separate objects, absence of aggregate source, compiler-job
count and native context count. `testutil.TensorTransferSpec` checks bounded
progress. Historical resource measurements are in
[the Scala investigation](archive/scala-test-investigation.md).

The current model tests do not request ChiselTest's opt-in simulation cache.
ChiselTest deletes the native object directory before Verilation, so repeated
test invocations rebuild native code. A no-op make in an existing directory is
not equivalent to a repeated model test. Compare fresh object directories with
the same compiler-cache policy; do not compare cached objects against clean
builds. The [simple MNIST compilation measurements](verilator-compilation.md)
record the time/memory tradeoff behind these defaults. They establish behavior
for this saved P=1 model, not performance or memory limits for larger models.

The [CI runner](ci.md#simulator-artifact-lifecycle-and-disk-diagnostics) archives
successful suite reports and then removes its simulator outputs after the forked
test JVM exits. Failed builds remain intact. Direct sbt/Make runs retain their
usual outputs. CI requires initially empty `test_run_dir/` and
`build/simulator-regression/`; move earlier failure evidence aside before retrying.

## Broader checks and command side effects

`test-single` validates a configured training name, then runs `reference`,
`test-model`, `test-nodes` in order. `test` selects it, except `MODEL=all` selects
`test-all`: operators, then retraining/testing each configured model. `verify`
aliases `test-single`; `verify-model` and `verify-nodes` also retrain. These are
not the same as `verify-uart` or the physical workflows in [fpga.md](fpga.md).
`coverage` runs sbt clean, all tests and coverage reporting; `sbt test` needs
prepared model-dependent data. `make all` can repeat preparation under parallel
Make; prefer explicit commands.

The complete CI fixture workflow is in [CI](ci.md). It prepares synthetic data
without training production models and checks compiled suite inventory, nonempty
JUnit results and every expanded node. The Python runner discovers all test
modules, rejecting skips and expected failures. Python training tests use tiny
temporary synthetic datasets; no MNIST download is needed. Setup must include
both training and CI test dependencies, including pyserial/PyYAML.

Normal outputs include `test_run_dir/`, `target/`, generated RTL, artifacts and
reference directories. `make clean` deletes artifacts, vectors, test resources
and ordinary Vivado/build outputs; preserve evidence first. It does not remove
unique physical verification report directories under `build/`.

Raw-input coverage uses `fpga.InputQuantizerSpec`: all 256 conversions for three
disposable calibrated QAT exports, exact byte encoding, stalls/reset and complete
integer-model comparisons at P=1/2/4. It never retrains or replaces saved models.
To replay an original MNIST sample with the existing saved classifier instead of
the default synthetic full-tensor fixture, first generate a new paired sample
with `scripts.generate_digits`, then run:

```bash
NN2HL_RAW_SAMPLES=build/uart-mnist-digit5 sbt -Dsimulator=verilator \
  "testOnly fpga.InputQuantizerSpec"
```

The exhaustive three-classifier checks still run. The integration cases use the
first validated paired sample and compare the quantized input boundary as well
as the integer output. This is simulation, without board programming or UART
hardware access. Serial bridge conversion/framing/metadata is checked separately
by `fpga.TensorUartBridgeSpec`.

For a bounded wrapper-only synthesis comparison using existing model artifacts:

```bash
sbt "Test / runMain fpga.InputQuantizerSynthesis mnist_int8 build/new-wrapper-comparison"
```

This emits matching P=1, 784-input/10-output UART wrappers with and without the
selected model's table. Synthesize each `TensorUartBridge.sv` separately for
`xc7a200tfbv484-2`, with a 10 ns `clock`, and compare utilization and input paths.
It does not elaborate `ModelTop`, route a board design or program a device.
