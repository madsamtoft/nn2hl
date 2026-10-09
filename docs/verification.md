# Hardware verification

## What each level checks

| Level | Implementation | What it validates |
| --- | --- | --- |
| Software references | `verification/generate_reference.py`, `verification/reference/` | Generates integer expected values from extracted model data; also executes ONNX Runtime without comparing its result |
| Standalone operator/module tests | Scala suites in `operators`, `controller`, `memory`, and `generator` | Focused arithmetic, traversal, storage, scheduling, and handshake cases |
| Extracted model nodes | `generator.ModelReferenceTest` | Elaborates each expanded node with `NodeTop` and compares against its saved node vectors |
| Complete generated model | `top.ModelTopTest` | Elaborates `ModelTop`, executes its ping-pong stages and tensor streams, and compares final integer output |
| FPGA evaluation | Vivado targets | Synthesis, resource/timing reports, implementation, bitstream creation, and programming; not an automated numerical comparison on the board |

ChiselTest elaborates hardware for functional simulation with Treadle or native Verilator. Tests do not require a prior `compile-model` run and do not consume its saved `FPGATop` RTL. Verilator tests simulate emitted RTL for the test top. `ModelTopTest` exercises the tensor interface, not the UART wrapper. FPGA flow details belong in [fpga.md](fpga.md); test selection for development belongs in [testing.md](testing.md).

## Data flow and prerequisites

1. Prepare QAT ONNX, extracted `model.json`, and parameter HEX files using [training](training.md).
2. Select the quantized artifact stem (`simple_mnist_int8`, or `gan_generator_int8` for training name `gan`).
3. Generate random quantized inputs and expected node/model outputs in Python. This is software computation, not hardware execution.
4. Run Scala tests. The loader reads model data, expands Conv/Linear post-processing, and tests elaborate the selected node or complete model.
5. Transfer inputs through ready/valid interfaces, collect outputs, and assert exact integer and stream-metadata equality. Tests report failures, checked vectors, and cycle counts.

Run from the repository root. Reference generation needs `artifacts/<QUANT_MODEL>.onnx`, `artifacts/<QUANT_MODEL>/model.json`, and all referenced parameter files, plus Python dependencies. Scala model tests need extracted data and matching vectors; they do not need to execute ONNX Runtime themselves. Custom training directories are not automatically used by these fixed paths.

Current model and node tests require `PARALLELISM=1` and batch size 1; complete execution also requires a single tensor chain. The Make default is 4. See [architecture](architecture.md) for operator/attribute restrictions. `small_resnet` is configured for training but its Add/branches are unsupported by the integer reference handlers and Scala executor. Passing extraction does not imply passing reference generation or hardware elaboration.

## Reference generation

The entry point is [verification/generate_reference.py](../verification/generate_reference.py). `make reference-only` supplies the quantized name and precision settings from `config.mk`.

| Python argument | Default | Make equivalent |
| --- | --- | --- |
| `--model` | Required unless `--all` | `QUANT_MODEL`, derived from `MODEL` |
| `--all` | Off; mutually exclusive with `--model` | No equivalent; discovers `artifacts/*/model.json` with a sibling root-level ONNX |
| `--tests` | 10 when invoked directly | `TEST_VECTORS=1` |
| `--seed` | `None` (nondeterministic) | Not forwarded by Make |
| `--requantize-fractional-bits` | 32 | `REQUANTIZE_FRACTIONAL_BITS=32` |
| `--softmax-fractional-bits` | 24 | `SOFTMAX_FRACTIONAL_BITS=24` |

Use positive vector counts. The Python CLI accepts arbitrary integers without validating positivity; Scala model/node tests reject nonpositive counts. Keep precision defaults for hardware comparisons.

Inputs are NumPy random integers uniformly sampled across the full quantized input range, shaped from JSON, then cast to the specified integer dtype. These are synthetic vectors, not MNIST evaluation samples. `--seed` makes input generation reproducible for the same shape/type and software environment; it does not seed training. With `--all`, each model initializes its own RNG using the supplied seed.

The generator dequantizes inputs, builds a temporary ONNX exposing the final internal output tensor, and runs ONNX Runtime's CPU provider. It quantizes that result into `quantized_output`, but neither compares it nor writes it as the expected output. Instead, `generate_node_references` executes the extracted integer graph and writes its final `hardware_output` to the model output file. Consequently, successful reference generation and model simulation do not prove agreement with the original QDQ ONNX graph. ONNX execution can still fail and prevent reference generation.

Integer handlers cover Conv, Linear, MaxPool, ReLU, Flatten, Reshape, Requantize, Softmax, and Tanh. Conv/Linear metadata is expanded into accumulator, optional activation, and optional requantization references. Handlers follow extracted node order, requiring each input to have been produced; extraction's broader operator support is not a promise of reference support.

### Vector layout and files

Outputs live in `verification/vectors/<QUANT_MODEL>/`:

```text
input_000.hex
output_000.hex
input_001.hex
output_001.hex
nodes/<sanitized-node-name>/input_000.hex
nodes/<sanitized-node-name>/output_000.hex
```

Indices have at least three decimal digits. Names replace characters outside letters, digits, `.`, `_`, and `-` with `_` and strip edge underscores. Expanded names such as `<layer>/Requantize` therefore have separate node directories.

Each file contains one uppercase hexadecimal value per line, without headers or shape metadata. NumPy flattens in C order (channel, row, column for `[C,H,W]`). Signed values are encoded as two's complement; line width comes from the reference array dtype. INT8 typically uses two digits, INT32 accumulators eight. Some handlers retain wider intermediate dtypes. Scala derives the semantic width, signedness, and element count from model metadata, validates that encoded values fit that width, and decodes accordingly; do not infer the tensor shape solely from a file.

Generation overwrites the indices requested but does not remove older vectors or obsolete node directories. It writes no seed/configuration provenance manifest. After changing models or precision, ensure that all vectors being consumed were regenerated for those settings; do not mix files from different runs.

For deterministic inputs:

```bash
python verification/generate_reference.py --model simple_mnist_int8 --tests 3 --seed 42
make test-model MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
make test-nodes MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
```

`ModelTopTest` requires exact indices `000` through the requested count minus one. `ModelReferenceTest` lexically sorts available input/output pairs per node and takes up to the requested count; fewer available pairs can silently reduce coverage. Both default to three vectors in direct sbt runs, while Make defaults to one. The Scala path helper prefers `verification/vectors/<model>` and otherwise falls back to `reference/vectors/<model>`; the generator writes only the former.

## Commands and test structure

The following targets are defined by the root Makefile. Python-only targets require the environment above; simulation requires sbt and the selected simulator. Defaults/overrides are described below the table.

| Target | Prerequisites and work | Result / verification level |
| --- | --- | --- |
| `reference-only` | Existing ONNX, JSON, parameters; generate Python references | Model/node HEX vectors; software only |
| `reference` | Train, export, extract, then `reference-only` | New artifacts/vectors; software only |
| `test-operators` | Standalone Scala cases; selects `operators.*` | Operator simulation assertions/logs; no retraining |
| `test-model` | Existing JSON, parameters, model vectors; run `top.ModelTopTest` | Complete model simulation, exact comparison, cycles/VCD |
| `test-nodes` | Existing JSON, parameters, node vectors; run `generator.ModelReferenceTest` | Per-node simulation, exact comparison, cycles/VCD |
| `test-single` | Validate training name against Make `MODELS`; `reference`, `test-model`, `test-nodes` in order | Retrained model plus both simulation levels |
| `test` | Default model: `test-single`; `MODEL=all`: `test-all` | Selected retraining/verification workflow |
| `test-all` | Operator suites, then `test-single` for each configured training name | Broad configured workflow; unsupported models can stop the run |
| `verify` | Alias dependency on `test-single` | Same retraining and simulation |
| `verify-model` | `reference`, then `test-model` | Retraining plus model simulation |
| `verify-nodes` | `reference`, then `test-nodes` | Retraining plus node simulation |
| `coverage` | sbt `coverageTest`: clean, coverage, all Scala tests, report, coverage off | Scala coverage report; model suites still need artifacts/vectors |

`test-model`, `test-nodes`, and `test-operators` enable elaboration-only checks via target-specific `VERIFY=true` (`-Dnn2hl.verify=true`). Normal FPGA generation defaults to false. The flag enables verification logic; it does not select tests or generate expected data.

| Make parameter | Default | Effect |
| --- | --- | --- |
| `MODEL` | `simple_mnist` | Training/workflow name; `all` is special only for `test` |
| `QUANT_MODEL` | `<MODEL>_int8`; `gan_generator_int8` for `gan` | Artifact/vector stem used by references and Scala tests |
| `TEST_VECTORS` | 1 | Python generation count and Scala requested count |
| `PARALLELISM` | 4 | Must be explicitly 1 for current node/model tests |
| `SIMULATOR` | `verilator` | Simulator selection for suites using `SimulationBackend` |
| Precision variables | 32 / 24 | Reference precision; see the discrepancy below |

To verify existing artifacts without retraining:

```bash
make reference-only MODEL=simple_mnist TEST_VECTORS=3
make test-model MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
make test-nodes MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
```

To retrain and verify one model:

```bash
make test-single MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
```

`make test MODEL=all PARALLELISM=1` retrains the six configured models; it is not every Scala suite and is not guaranteed to pass unsupported workloads. Avoid `make all` for a single ordered preparation/verification run: its independent prerequisites can duplicate training or overlap writes under parallel Make.

Tests are under `src/test/scala/`. `operators` covers arithmetic/activations and standalone operator behavior; `controller` covers traversal/layout/window addressing; `memory` covers tensor storage; `generator` contains planner, connection, shared-memory, and sequential-execution regressions as well as model-node verification. `model.ModelLoaderTest` depends on selected extracted data. Use [testing.md](testing.md) to select the narrowest affected suites. CI currently selects `operators.*` and the artifact-independent simulator compatibility regression.

Direct sbt runs need explicit model properties to avoid default-count differences:

```bash
sbt -Dmodel=simple_mnist_int8 -Dtests=3 -Dparallelism=1 -Dsimulator=verilator -Dnn2hl.verify=true "testOnly top.ModelTopTest"
sbt "testOnly controller.ConvChannelAddressSpec memory.TensorMemoryTest"
```

`build.sbt` forwards those test properties into forked JVMs. Direct runs using `testutil.SimulationBackend` default to Treadle; Make defaults to Verilator. To use Treadle through Make, pass `SIMULATOR=treadle` for a helper-based suite. Check [requirements](../notes/REQUIREMENTS.md) for the CI-pinned native simulator and [split-build compatibility](testing.md#verilator-split-build-compatibility) for the test-only aggregate C++ workaround. Model/node suites request VCD traces, produced with simulation artifacts under `test_run_dir/`; standalone suite annotations differ.

## Integer accuracy and precision

Comparisons in model/node tests are exact integer assertions, not floating-point tolerances. The transfer helpers check data, valid lane masks, and final-beat `last`, while send/receive logic respects ready/valid acceptance and watchdog bounds. Model tests also check input/output lengths and the idle interface after a transaction. Cycle counts describe functional simulation, not measured FPGA throughput; watchdog estimates and parallelism projections are not timing guarantees.

Activations/weights normally use signed INT8 and biases/accumulation INT32. Conv/Linear software handlers compute in INT64 then cast to INT32; MAC hardware has finite signed accumulation widths. These handlers multiply quantized values directly rather than subtracting nonzero input/weight zero points, consistent with the symmetric QAT assumption. Arbitrary asymmetric models are not established as supported. ReLU clamps at zero, MaxPool selects existing integer values, and shape nodes preserve element order.

Requantization multiplies by a fixed-point scale constant, rounds the product to nearest with ties to even, adds the output zero point, then saturates to the output range (Python currently emits INT8 `[-128,127]`). Softmax subtracts the group maximum, uses quantized exponentials, normalizes with rounded division, applies output zero point, and saturates. Tanh uses quantized lookup values in hardware and floating-point Tanh followed by quantization in the reference.

### Precision and rounding discrepancies

`config.mk` passes `REQUANTIZE_FRACTIONAL_BITS` and `SOFTMAX_FRACTIONAL_BITS` both to the Python CLI and as JVM properties. `build.sbt` forwards those properties to tests (the standalone `RequantizeTest` reads its precision property for expected arithmetic), but [NodeBuilder](../src/main/scala/generator/NodeBuilder.scala) does not read them. `Requantize` instantiates `RequantizeLane` at its default 32 fractional bits; generated Softmax uses its default 24. The FPGA run also does not forward those precision properties to its forked elaboration JVM. Overriding Make variables changes expected values without reconfiguring generated-model arithmetic. Keep **32 and 24** for model comparison; default matching alone does not eliminate all rounding differences.

There is a separate tie-breaking difference: Python uses NumPy `rint` (ties to even) for the requantization multiplier and exponential constants; Scala uses `Math.round`/`math.round` (half ties toward positive infinity). Tanh references quantize float32 results through ONNX Runtime QuantizeLinear, while the Scala lookup generator uses `math.round`; this is another distinct numerical path. Requantization's runtime product rounding is ties to even on both sides, but its constant construction can differ on exact half ties. Softmax's Python floating-point quotient rounding also differs in implementation from hardware integer division. Investigate boundary mismatches directly; do not replace exact checks with a tolerance or assume that precision flags synchronize the two paths. No behavioral fix is included in this documentation.

## Diagnose failures

Preserve the failing input/output pair, extracted parameters, model name, count, precision, simulator, and source revision before regenerating anything. Make reference generation has no seed override and can replace the failure. The [reference-mismatch skill](../.agents/skills/debug-reference-mismatch/SKILL.md) provides the focused debugging workflow.

1. Check prerequisites: matching model stem, JSON/parameter paths, positive counts, current vectors, batch size 1, and `PARALLELISM=1`. Missing files or simulator compile errors are not numerical mismatches.
2. Run `test-nodes` against the preserved vectors to find the earliest failing expanded node. If nodes pass but the full model fails, inspect shared scheduling/storage and tensor ownership. A targeted ScalaTest `-z` name filter can narrow an individual node case after finding its test name.
3. Check lengths and layout against JSON/model inference: batch removal, channel/row/column ordering, flattening, pooling dimensions, and reshape targets. Python Reshape directly uses the extracted target; Scala performs ONNX shape resolution, so zero/inferred dimensions warrant inspection.
4. Decode values using metadata width and signedness. Check INT32 overflow/wrapping, accumulator outputs before requantization, scale/zero points, constants, rounding ties, and saturation. Wider HEX formatting does not change the intended semantic width.
5. For shifted, missing, or repeated values, inspect traversal requests, RAM response timing, valid/ready acceptance, lane masks, `last`, and ping-pong ownership. Use the VCD and [architecture ownership map](architecture.md) to locate the responsible module.
6. Re-run the narrow failing test after any separately authorized fix, then model verification for shared changes. A timeout warrants checking stalled handshakes and the watchdog estimate as well as arithmetic latency.

A reference-handler bug is possible: software references intentionally mirror hardware and are not an independent proof of ONNX equivalence. Inspect the corresponding ONNX result when that distinction matters; the current generator does not report its difference from the integer result.

## Limits

Random vectors test only sampled behavior, with one vector by Make default. No training quality/accuracy evaluation, exhaustive arithmetic proof, or automatic ONNX-versus-integer equivalence check is implemented by these commands. Node count truncation and stale files can reduce or invalidate coverage. Shared reference/hardware assumptions can hide errors.

Functional simulation does not establish synthesis success, board pin correctness, timing closure, power/resource suitability, or UART/physical FPGA correctness. The Vivado workflow provides reports and programming, but no automated host/board inference comparison. Use [fpga.md](fpga.md) for those separate stages.
