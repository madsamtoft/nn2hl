# Test selection and infrastructure

## Choose the smallest useful check

For reference data flow, numerical comparison, and mismatch diagnosis, see [verification](verification.md); for artifact preparation, see [training](training.md).

Run commands from the repository root. Standalone Scala tests usually do not need training or model references. Make targets configure model verification properties through `config.mk`.

| Change/check | Command | Side effects/prerequisites |
| --- | --- | --- |
| One standalone suite | `sbt "testOnly controller.ConvChannelAddressSpec"` | Substitute the fully qualified suite from its package/class declaration |
| Production UART cores and bridge | `sbt -Dsimulator=verilator "testOnly fpga.UartSpec fpga.TensorUartBridgeSpec"` | Exact real-baud framing/stop timing, RX synchronization/reset/errors, bridge stalls/faults/partial beats and repeated 784/10 requests at P=1/2/4; no saved model artifacts |
| Mini PLL/reset | `make fpga-clock-sim MODEL=mnist` | Retained vendor PLL/UNISIM board simulation: output periods, lock/reset and UART idle; no programming. See [clocking](fpga-clocking.md) |
| Planner or memory connection | `sbt "testOnly generator.ExecutionPlanSpec generator.DirectMemoryReadSpec"` | Standalone generator regression tests |
| Chained execution and fallback | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.SequentialExecutionSpec model.MemoryHandlerOperatorsSpec generator.SharedConvSpec generator.StoredConvSpec"` | Standalone stream stalls, quantization, ownership, reset/restart, spaced convolution writes and the original stored path |
| Tensor memory | `sbt "testOnly memory.TensorMemoryTest"` | Standalone memory regression tests |
| Banked activation foundation | `sbt -Dsimulator=verilator "testOnly memory.BankedActivationMemorySpec"` | Standalone P=1/2/4/8 protocol tests and P=1/2/4/8/16 RTL structure checks; does not establish routed model timing |
| Scalar-lane execution | `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly controller.LaneTraversalSpec generator.BankedReadDispatcherSpec model.ParallelExecutionSpec model.MemoryHandlerOperatorsSpec"` | P=1/2/4/8 lane progression, pooling, stalls, reset, layouts, addressed writes and scalar fallbacks; see [measured integration](parallel-scalar-execution.md) and [P=8 validation](parallel-p8-validation.md) |
| All operator suites | `make test-operators` | Selects `operators.*` only |
| Scala compilation | `sbt compile` | Compiles production Scala; does not generate FPGA RTL |
| Complete model | `make test-model MODEL=simple_mnist PARALLELISM=1` | Existing extracted model and matching reference vectors required |
| Bounded transfer watchdogs | `sbt -Dsimulator=verilator "testOnly testutil.TensorTransferSpec"` | Four regressions exercise blocked load/drain, delayed readiness and strict phase budgets; no model artifacts |
| Complete-model protocol stress | `sbt -Dsimulator=verilator -Dnn2hl.verify=true -Dmodel=mnist_int8 -Dtests=1 -Dparallelism=4 "testOnly top.ModelTopTest -- -z deterministic"` | Saved integer references; P=1/2/4 only; bubbles, sustained/final-beat stalls, repeated inferences and reset cancellation. Stress clocks are excluded from benchmarks |
| Individual model nodes | `make test-nodes MODEL=simple_mnist PARALLELISM=1` | Existing extracted model and matching reference vectors required |
| One trained model end to end | `make test-single MODEL=simple_mnist PARALLELISM=1` | Trains, extracts, generates references, verifies model and nodes |
| Operator tests plus configured models | `make test MODEL=all PARALLELISM=1` | Retrains each configured model; does not select every Scala suite |
| Every Scala suite | `sbt test` | Model-dependent suites need matching artifacts, references, and JVM properties |

For shared scheduling/storage changes, include affected `generator`, `controller`, and `memory` suites: `make test-operators` does not cover them. Broaden to model verification when integration behavior changes. Configured models may encounter current graph/operator constraints; see [architecture](architecture.md).

At P=1/2/4, `ModelTopTest` runs the ordinary saved-vector comparison and a
separate deterministic stress test. To run the ordinary cycle measurement
alone, append `-- -z reference` to `testOnly top.ModelTopTest`. Both input
loading and output draining are bounded without adding handshake clocks.
See [complete-model robustness](functional-robustness.md) for seeds, observed
coverage, diagnostics, saved-artifact commands and validation results.

Automatic chaining is enabled by default. For a comparison with one stored stage per operator, use `sbt -Dnn2hl.chainOperators=false -Dmodel=mnist_int8 -Dtests=1 -Dsimulator=verilator "testOnly top.ModelTopTest"`. The property is forwarded to forked tests and generators; `sbt -Dnn2hl.chainOperators=false "runMain top.ShengtengMiniTop mnist_int8 1"` emits the fallback FPGA implementation. Keep baseline/candidate RTL and reports in separate directories when comparing. The cycle comparison and routed evidence for this change are recorded in [operator chaining](operator-chaining.md).

## Configuration and prerequisites

Tensor view elimination is enabled with operator chaining. Use
`-Dnn2hl.eliminateViews=false` to compare against the retained chained implementation
with stored Flatten/Reshape stages. `-Dnn2hl.chainOperators=false` retains every
stored operator, including shape operations. The view switch is forwarded to
forked tests and FPGA generators.

`sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly generator.ExecutionPlanSpec model.TensorViewSpec controller.ReadLayoutSpec model.QuantizationTransitionSpec"`
checks deterministic view planning, packed input/output aliases, spaced Linear
sweeps, compaction fallback, ownership, stalls, reset/restart and quantization
boundaries. Include the shared execution/memory suites above and saved-vector
model/node comparisons when changing this behavior. Results and the matching
100 MHz FPGA comparison are recorded in [tensor views](tensor-views.md).

- `config.mk` defines model names and defaults: `MODEL=simple_mnist`, `TEST_VECTORS=1`, `PARALLELISM=1`, requantization fractional bits 32, and softmax fractional bits 24.
- `QUANT_MODEL` defaults to `<MODEL>_int8`, except `gan` uses `gan_generator_int8`. `ModelLoader` reads `artifacts/<QUANT_MODEL>/model.json`.
- Make passes model, vector count, parallelism, precision, and verification flags to sbt. The immutable Scala `NumericalPrecision` configuration reads the precision properties once at each model/node construction boundary and passes them to Requantize and Softmax. Direct Scala runs default to 32/24; use `-DrequantizeFractionalBits=<n> -DsoftmaxFractionalBits=<n>` when overriding them.
- `top.ModelTopTest` measures actual P=1/2/4/8 execution against existing integer vectors; P>1 replicates scalar Conv/Linear/MaxPool/sequential chains and retains an explicit Softmax fallback. Saved node references also run at P=2/4/8 through isolated banked executors. A fallback-aware watchdog does not assume every stage scales with P. `make test-model MODEL=<name> PARALLELISM=2` consumes matching existing vectors without training. Repeat with P=4 or P=8; numerical support and routed timing acceptance are separate checks.
- `reference-only` generates vectors from extracted artifacts. `test-model` and `test-nodes` consume existing artifacts and vectors; they do not regenerate either. `reference`, `test-single`, and `test MODEL=all` include training. Avoid these training targets for unrelated Scala changes.
- `REFERENCE_SOURCE=integer` preserves legacy reference paths and expectations. `REFERENCE_SOURCE=onnx` selects original-ONNX model expectations under `verification/vectors/onnx/<model>`; node expectations remain integer. Use the same `REFERENCE_SEED` for identical inputs across sources. Direct sbt uses `-DreferenceSource=onnx`; see [verification](verification.md) for provenance and exact-difference diagnostics.
- Python setup is in [README](../README.md) and [requirements](../notes/REQUIREMENTS.md). On macOS, Make defaults to `python3`; activate `.venv` or pass `PYTHON=.venv/bin/python`. Linux/Windows defaults point to the repository virtual environment.
- Direct sbt runs using `testutil/SimulationBackend.scala` default to Treadle; Make passes `SIMULATOR=verilator` by default. Use `SIMULATOR=treadle` for Make or `sbt -Dsimulator=verilator "testOnly <package.Suite>"` for direct sbt. Check whether the selected suite uses the helper. `build.sbt` forwards the simulator property to forked tests.
- Generated outputs include `artifacts/`, `verification/vectors/`, `src/test/resources/models/`, `test_run_dir/`, `generated/`, and sbt build directories. Fix source code and regenerate outputs.

Use `make -n <target> ...` to inspect commands without executing recipes. Report the checks run and any failures or prerequisites that prevented validation.

Run the complete supported Python suite with `python3 -B -m ci.run_python`.
It discovers every `test_*.py` module under `tests/` and `verification/`, rejects
empty modules, and fails on skips or expected failures. The reproducible CI
environment uses `ci/requirements.txt` plus `ci/training-requirements.txt`;
the [setup action](../.github/actions/setup-python/action.yml) specifies the CPU
PyTorch installation. The developer training requirements are unpinned and do
not include all test dependencies (for example, PyYAML). Check the selected
interpreter with `python3 --version` and `python3 -m pip check`. Training tests
use tiny synthetic datasets and temporary exports without downloading MNIST;
extraction/reference tests use temporary artifacts rather than saved model data.

For Makefile changes, run `python3 -B -m unittest discover -s tests -p test_makefile.py -v`. These tests use temporary Makefile trees and command stubs to check recursive overrides, standalone defaults, working directories, ordered preparation, failure propagation, and verification-only selection without training or installing dependencies. Training settings are isolated from the caller's environment; explicit environment/command-line precedence, including `DEVICE`, remains tested. See the [Python failure investigation](python-test-investigation.md) for the architecture-audit failures and their repair.

Prepare references before testing existing models:

```bash
make reference-only MODEL=simple_mnist
make test-model MODEL=simple_mnist PARALLELISM=1
make test-nodes MODEL=simple_mnist PARALLELISM=1
```

`make all` has independent `train-onnx` and `test` prerequisites and can train more than once; under `make -j` they can overlap. Use `train-onnx` followed by reference generation and testing, or the ordered `test-single` recipe. `verify` aliases `test-single`; `verify-model` and `verify-nodes` also retrain via `reference`. `coverage` invokes the `coverageTest` sbt alias, which cleans and runs all Scala suites, not only operators. CI uses the separate Python, Scala and generated-model jobs described in [CI regression coverage](ci.md); it does not invoke training Make targets.

Explicit `simulator=verilator` now adds the backend annotation even when a suite supplies only tracing annotations or no annotations. Both direct Conv suites also use the shared selector. The default remains Treadle for local callers; BlackBox-dependent tests require Verilator. ModelLoaderTest fails on missing artifacts rather than launching training, and ModelReferenceTest requires the requested number of vectors for every node. CI additionally checks compiled suite discovery and nonempty successful JUnit reports, so unmatched suite names cannot produce a green job.

## Complete Scala suite and host concurrency

The complete supported suite can run in one forked test JVM. Prepare the
synthetic CI fixtures/references, then run every discovered suite against the
strict two-vector chain corpus:

```bash
python3 -B -m ci.generate_models
python3 -B -m ci.check_references
sbt -Dsimulator=verilator -Dmodel=ci_chain_int8 -Dtests=2 -Dparallelism=1 -DreferenceSource=integer -Dnn2hl.verify=true -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 ciDiscover test
```

This selects all 44 suites with the current fixtures. `ciDiscover` writes `target/ci-suites.txt`;
the reviewed classification is `ci/scala-suites.json`. CI's `ci.run_scala`
entry points additionally validate exact suite/report coverage and provenance.
They use the same test policy as direct sbt and Make; no suite batching or
per-suite JVM grouping is configured. Existing trained-model verification
remains a separate workflow using its own artifacts and strict references.

`build.sbt` sets `Test / parallelExecution := false` and retains `fork := true`
with the existing 4 GiB test heap. Explicit root test/verify/coverage Make goals
also serialize their recipes under `make -j`, preventing simultaneous sbt
processes from sharing simulator/build outputs. `PARALLELISM` selects hardware
lanes and does not set host concurrency. Native compilation still uses
ChiselTest's processor-count job bound. Run independent test commands one at
a time in a shared checkout; this is not an interprocess lock. The documented
`make all` preparation caveat still applies.

For Verilator, `testutil.SimulationBackend` uses the public context `threads(1)`
API through a test-only C++ include before constructing each model, as well as
explicit `--threads 1`. These models already use single-threaded native
execution. Verilator 5.044 otherwise creates a host-sized context pool; with
ChiselTest 0.6.2's library lifecycle on macOS those unused workers accumulate
across simulations until native thread creation aborts. The context setting
prevents their allocation without changing RTL, simulation cycles, assertions,
tracing or the selected backend. The default Treadle selection remains available.
`SimulationBackendSpec` observes the actual native context count and checks
registered simulation behavior. See the [investigation](scala-test-investigation.md)
for reproduction, resource measurements and repeated complete-run results.

## Verilator split-build compatibility

ChiselTest 0.6.2 supplies `-include V<top>.h` globally. Verilator 5.044's split C++ build then appends `-include V<top>__pch.h.fast` or `.slow`. GCC cannot consume a PCH after the first header's C++ tokens; those fallback text files do not exist even when their `.gch` files were generated successfully. This produces a missing-header compilation failure before reference comparison. See [GCC's PCH constraints](https://gcc.gnu.org/onlinedocs/gcc/Precompiled-Headers.html).

`testutil.SimulationBackend` therefore appends zero-valued `--output-split`, `--output-split-cfuncs`, and `--output-split-ctrace` options for Verilator, overriding suite-specific splitting requests. This selects an aggregate C++ build without the incompatible PCH rules. It leaves RTL, simulator backend, tracing, assertions, and reference coverage unchanged. Larger aggregate translation units can cost compiler memory/time; remove the workaround only after validating an updated ChiselTest/Verilator combination. Suites bypassing this helper do not receive the compatibility options.

Run the artifact-independent regression with:

```bash
sbt -Dsimulator=verilator "testOnly testutil.SimulationBackendSpec"
```

The test requests splitting at one operation, checks simulated behavior, and checks that the effective generated Makefile uses `VM_PARALLEL_BUILDS = 0`. CI includes it after operator tests. It reproduces the missing-PCH failure with the old helper and passes with the compatibility options on Linux/GCC. This is separate from the previously observed Verilator 5.052 `WData` harness incompatibility; keep the documented 5.044 toolchain for now.

The investigation used the same existing artifacts/vectors, Verilator 5.044, and GCC 16.2.1 for current code and an isolated archive of `50afdb0` (before `9278882`, `123c0d6`, and `237e7aa`). That earlier revision also failed `mnist` compilation while `simple_mnist` passed: the smaller model had `VM_PARALLEL_BUILDS = 0`, while the larger model had 1. The PCH `.gch` files existed, the failure repeated with `make -j1`, and removing only the earlier forced top-header include let a failing translation unit compile. This establishes a build-strategy compatibility issue, not a dependence on test order or the latest architecture refactors. It does not identify the first affected repository/toolchain revision.

On Linux, the fixed `simple_mnist` and `mnist` model tests both passed exact reference comparison independently and in consecutive runs using the same model-test directory. The tiny regression also passed with Clang 22.1.8 using matching compiler settings. A separate original split translation unit compiled with matched Clang PCH settings, which shows the reported GCC missing-header failure is compiler-sensitive. The simulator regression and the same model-verification workflow have also been validated on macOS with Verilator 5.044.

Additional Linux validation used one existing vector per model/node: all 6 `simple_mnist` node cases and all 15 `mnist` node cases passed exact comparison. The `operators.ConvTest`, `operators.MaxPoolTest`, and `operators.SoftmaxTest` suites passed all 25 cases. Only those two models had extracted artifacts available; no training or reference regeneration was needed.

## Reference-source regression tests

Run `python3 -B -m unittest discover -s verification -p 'test_*.py' -v` for synthetic ONNX/integer generation, deterministic inputs, serialization, provenance isolation, and Make argument propagation. These tests create temporary artifacts and do not train models. Run `sbt "testOnly testutil.ReferenceSourceSpec"` for Scala vector-path selection, and repeat with `-DreferenceSource=onnx` to check the selected source in forked tests.

The same selections now cover the shared strict provenance preflight, vector
hashes, exact canonical indices, identity/precision failures and explicit legacy
compatibility. Ordinary saved artifacts with older manifests need an intentional
`ALLOW_LEGACY_REFERENCES=true` Make override or
`-Dnn2hl.allowLegacyReferences=true` for sbt; logs label them UNVERIFIED and
available identity mismatches still fail. See [the provenance policy](verification.md#provenance-preflight-and-legacy-compatibility).

The same Python command covers extraction of equal/changed Q/DQ formats, ordered conversions around shape nodes, signed values, zero points, rounding and saturation against original ONNX quantizer outputs. `sbt "testOnly model.QuantizationTransitionSpec operators.RequantizeTest"` covers explicit-node loading, existing requantization arithmetic, stalls, shape changes and restart without model artifacts. For affected existing models, re-extract only their ONNX (for example `python3 -B -m training.extract artifacts/mnist_int8.onnx`), regenerate both source directories with the same seed, then run `test-nodes` and `test-model`. This does not require training or an FPGA build.

Parallel Linear: `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.ParallelLinearSpec model.TensorViewSpec"` covers neuron partitioning, parameter/activation alignment, stalls, layouts, restart, capacity and cycle scaling. See [parallel Linear](parallel-linear.md). Existing node/model references can be consumed with `make test-nodes MODEL=<name> PARALLELISM=2` and P=4; banked node cycle boundaries include loading/gather, while P=1 retains its original streaming/stored boundary.

Parallel Conv: `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.ParallelConvSpec"`
covers complete-window assignment, shared channel-banked parameters, broadcast,
divergent scalar stalls, odd/partial tensors, padding/stride, channel spacing,
delayed responses/writes, reset/restart, chained/stored tails, capacity and cycle
scaling. Include the affected banked fabric/dispatcher/controller/chaining suites
above and saved node/model comparisons at P=1/2/4. The reproducible synthetic
benchmark is `python3 -m verification.benchmarks.parallel_conv`; existing MNIST
artifacts and reference vectors must be reused without training or regeneration.
See [parallel Conv](parallel-conv.md) for measurement boundaries and routed evidence.

## Physical FPGA infrastructure

`python3 -B -m unittest discover -s tests -p 'test_fpga*.py' -v` runs mocked
serial transactions, strict discovery, failure/recovery/order/report tests and
build-identity gates without accessing hardware. Make integration is covered by
`test_makefile.py`. The full Python runner includes these tests. No production
UART core, framing/ready-valid or tensor-bridge regressions were removed; only
standalone heartbeat/echo harnesses were retired. The Mini vendor PLL/reset
bench remains `make fpga-clock-sim`. Physical smoke commands and the explicit
sweep operation are documented in [FPGA workflow](fpga.md).
