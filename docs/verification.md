# Hardware verification

## What each level checks

| Level | Implementation | What it validates |
| --- | --- | --- |
| Software references | `verification/generate_reference.py`, `verification/reference/` | Selects integer or original-ONNX model expectations; node expectations remain integer; reports exact differences between sources |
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

Node tests require `PARALLELISM=1`. Complete-model tests support P=1/2/4, batch size 1 and a single tensor chain; P=2/4 replicate scalar sequential/MaxPool stages and report scalar Conv/Linear/Softmax fallbacks. The Make default remains 1. See [architecture](architecture.md) and [parallel scalar execution](parallel-scalar-execution.md) for restrictions and measured results. `small_resnet` remains excluded because Add/branches are unsupported. Passing extraction does not imply passing reference generation or hardware elaboration.

## Reference generation

The entry point is [verification/generate_reference.py](../verification/generate_reference.py). `make reference-only` supplies the quantized name and precision settings from `config.mk`; the same precision properties configure generated model hardware.

| Python argument | Default | Make equivalent |
| --- | --- | --- |
| `--model` | Required unless `--all` | `QUANT_MODEL`, derived from `MODEL` |
| `--all` | Off; mutually exclusive with `--model` | No equivalent; discovers `artifacts/*/model.json` with a sibling root-level ONNX |
| `--tests` | 10 when invoked directly | `TEST_VECTORS=1` |
| `--reference-source` | `integer`; alternative `onnx` | `REFERENCE_SOURCE=integer` |
| `--seed` | `None` (nondeterministic) | `REFERENCE_SEED` (unset by default) |
| `--requantize-fractional-bits` | 32 | `REQUANTIZE_FRACTIONAL_BITS=32` |
| `--softmax-fractional-bits` | 24 | `SOFTMAX_FRACTIONAL_BITS=24` |

Use positive vector counts. The Python CLI accepts arbitrary integers without validating positivity; Scala model/node tests reject nonpositive counts. Keep precision defaults for hardware comparisons.

Inputs are NumPy random integers uniformly sampled across the full quantized input range, shaped from JSON, then cast to the specified integer dtype. These are synthetic vectors, not MNIST evaluation samples. `--seed` makes input generation reproducible for the same shape/type and software environment; it does not seed training. With `--all`, each model initializes its own RNG using the supplied seed.

`integer` preserves the existing model expectations from the extracted integer graph. `onnx` runs the original ONNX graph with ONNX Runtime's CPU provider and uses its actual final graph output, including final Q/DQ and shape operations. Graph optimizations are explicitly disabled to retain original operators rather than substituting approximate fused quantized kernels. This policy is logged and recorded as `onnxruntime_graph_optimization` in the manifest. Floating-point graph outputs are quantized into the extracted hardware output format through ONNX Runtime QuantizeLinear; integer outputs use that format directly. This does not expose a pre-quantization internal tensor as a substitute for the original graph output.

Both modes use the same random-input algorithm, input quantization, shapes and HEX serialization. Use the same `REFERENCE_SEED`/`--seed` to obtain identical inputs across separate runs; omitting the seed retains the existing nondeterministic behavior. Both computations run for each vector, with exact mismatch counts and maximum absolute integer differences printed and recorded. Generation reports differences without rejecting them; hardware verification still compares exactly against the selected source and can fail in ONNX mode.

All `nodes/` inputs and expectations remain based on the extracted integer implementation, including inside an ONNX run directory. They do not represent ONNX intermediate activations and cannot establish ONNX equivalence when they pass. Logs and `reference.json` identify model and node origins separately. No arithmetic or tolerance is changed.

Integer handlers cover Conv, Linear, MaxPool, ReLU, Flatten, Reshape, Requantize, Softmax, and Tanh. Conv/Linear metadata is expanded into accumulator, optional activation, and optional requantization references. Handlers follow extracted node order, requiring each input to have been produced; extraction's broader operator support is not a promise of reference support.

Activation Q/DQ format changes are explicit signed-INT8 Requantize nodes in extracted JSON. Shape and selection operations preserve their physical input format; a later quantizer converts it instead of merely relabeling its scale. Each changed boundary is retained in order, since combining conversions can lose intermediate rounding or saturation. Matching scale/type/zero point adds no stage. Re-extract affected artifacts before generating references with this representation.

### Vector layout and files

Integer outputs retain `verification/vectors/<QUANT_MODEL>/`; ONNX outputs use `verification/vectors/onnx/<QUANT_MODEL>/`. Switching sources leaves the other source's vectors intact. Each directory contains:

```text
input_000.hex
output_000.hex
input_001.hex
output_001.hex
nodes/<sanitized-node-name>/input_000.hex
nodes/<sanitized-node-name>/output_000.hex
reference.json
```

Indices have at least three decimal digits. Names replace characters outside letters, digits, `.`, `_`, and `-` with `_` and strip edge underscores. Expanded names such as `<layer>/Requantize` therefore have separate node directories.

Each file contains one uppercase hexadecimal value per line, without headers or shape metadata. NumPy flattens in C order (channel, row, column for `[C,H,W]`). Signed values are encoded as two's complement; line width comes from the reference array dtype. INT8 typically uses two digits, INT32 accumulators eight. Some handlers retain wider intermediate dtypes. Scala derives the semantic width, signedness, and element count from model metadata, validates that encoded values fit that width, and decodes accordingly; do not infer the tensor shape solely from a file.

`reference.json` records model/node sources, seed, requested count, precision, shapes, quantization, original ONNX output name, software versions, ONNX/JSON/parameter hashes, and source-comparison results. Generation rejects a manifest declaring another source before overwriting vectors. Existing integer directories without a manifest remain supported.

Generation overwrites the indices requested within the selected source, but does not remove older vectors or obsolete node directories. The manifest describes the requested indices only. After changing models or precision, ensure that all vectors being consumed were regenerated for those settings; do not mix files from different runs.

For deterministic inputs:

```bash
python verification/generate_reference.py --model simple_mnist_int8 --tests 3 --seed 42
make test-model MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
make test-nodes MODEL=simple_mnist PARALLELISM=1 TEST_VECTORS=3
```

`ModelTopTest` requires exact indices `000` through the requested count minus one. `ModelReferenceTest` lexically sorts available input/output pairs per node and takes up to the requested count; fewer available pairs can silently reduce coverage. Both default to three vectors in direct sbt runs, while Make defaults to one. For integer mode, the Scala path helper retains its fallback from `verification/vectors/<model>` to `reference/vectors/<model>`. ONNX mode only reads `verification/vectors/onnx/<model>` and never falls back to integer vectors.

To compare sources without retraining:

```bash
make reference-only MODEL=mnist REFERENCE_SOURCE=integer REFERENCE_SEED=42
make reference-only MODEL=mnist REFERENCE_SOURCE=onnx REFERENCE_SEED=42
make test-model MODEL=mnist REFERENCE_SOURCE=onnx PARALLELISM=1
make test-nodes MODEL=mnist REFERENCE_SOURCE=onnx PARALLELISM=1
```

The last command checks integer node references stored alongside the ONNX model expectations. Source selection propagates through existing recursive reference/verification targets; targets that already train still train. Direct Python accepts `--reference-source onnx`; direct sbt uses `-DreferenceSource=onnx`, forwarded to the forked test JVM.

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
| `REFERENCE_SOURCE` | `integer` | Model expectation source and vector directory; nodes stay integer |
| `REFERENCE_SEED` | Unset | Optional reproducible Python input seed |
| `PARALLELISM` | 1 | Required value for current node/model tests |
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

`make test MODEL=all` retrains the five configured models; it is not every Scala suite. Avoid `make all` for a single ordered preparation/verification run: its independent prerequisites can duplicate training or overlap writes under parallel Make.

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

Requantization subtracts the input zero point (zero for existing accumulator post-processing), multiplies by a fixed-point scale constant, rounds the product to nearest with ties to even, adds the output zero point, then saturates to the output range (Python currently emits INT8 `[-128,127]`). Softmax subtracts the group maximum, uses quantized exponentials, normalizes with rounded division, applies output zero point, and saturates. Tanh uses quantized lookup values in hardware and floating-point Tanh followed by quantization in the reference.

### Precision and rounding discrepancies

`config.mk` passes `REQUANTIZE_FRACTIONAL_BITS` and `SOFTMAX_FRACTIONAL_BITS` to Python reference generation and to sbt as JVM properties. [NumericalPrecision](../src/main/scala/config/HardwareConfig.scala) reads them once at each model/node construction boundary; [NodeBuilder](../src/main/scala/generator/NodeBuilder.scala) then explicitly passes them to Requantize and Softmax. `build.sbt` forwards the same properties to both forked test and `runMain` JVMs, so `ModelTop` and `FPGATop` use the selected precision. Standalone Scala use defaults to **32** and **24** when the properties are absent. For a Make workflow, regenerate reference vectors whenever either precision setting changes.

There is a separate tie-breaking difference: Python uses NumPy `rint` (ties to even) for the requantization multiplier and exponential constants; Scala uses `Math.round`/`math.round` (half ties toward positive infinity). Tanh references quantize float32 results through ONNX Runtime QuantizeLinear, while the Scala lookup generator uses `math.round`; this is another distinct numerical path. Requantization's runtime product rounding is ties to even on both sides, but its constant construction can differ on exact half ties. Softmax's Python floating-point quotient rounding also differs in implementation from hardware integer division. Investigate boundary mismatches directly; do not replace exact checks with a tolerance or assume that precision flags synchronize the two paths. No behavioral fix is included in this documentation.

## Diagnose failures

Preserve the failing input/output pair, manifest, extracted parameters, model name, count, precision, simulator, and source revision before regenerating anything. Regeneration within one source can replace the failure; use `REFERENCE_SEED` to reproduce seeded inputs. The [reference-mismatch skill](../.agents/skills/debug-reference-mismatch/SKILL.md) provides the focused debugging workflow.

1. Check prerequisites: matching model stem, JSON/parameter paths, positive counts, current vectors, batch size 1, and supported power-of-two parallelism (node tests still require P=1). Missing files or simulator compile errors are not numerical mismatches.
2. Run `test-nodes` against the preserved vectors to find the earliest failing expanded node. If nodes pass but the full model fails, inspect shared scheduling/storage and tensor ownership. A targeted ScalaTest `-z` name filter can narrow an individual node case after finding its test name.
3. Check lengths and layout against JSON/model inference: batch removal, channel/row/column ordering, flattening, pooling dimensions, and reshape targets. Python Reshape directly uses the extracted target; Scala performs ONNX shape resolution, so zero/inferred dimensions warrant inspection.
4. Decode values using metadata width and signedness. Check INT32 overflow/wrapping, accumulator outputs before requantization, scale/zero points, constants, rounding ties, and saturation. Wider HEX formatting does not change the intended semantic width.
5. For shifted, missing, or repeated values, inspect traversal requests, RAM response timing, valid/ready acceptance, lane masks, `last`, and ping-pong ownership. Use the VCD and [architecture ownership map](architecture.md) to locate the responsible module.
6. Re-run the narrow failing test after any separately authorized fix, then model verification for shared changes. A timeout warrants checking stalled handshakes and the watchdog estimate as well as arithmetic latency.

A reference-handler or extraction bug is possible: integer references intentionally mirror hardware and are not an independent proof of ONNX equivalence. Use the source-comparison diagnostics and ONNX model expectations when that distinction matters.

### MNIST investigation and remaining approximations

The confirmed extraction defect was an omitted post-Flatten conversion: MaxPool/Flatten stores scale `0.05425221845507622`, while Linear consumes `0.05350131541490555`. Previously the format was relabeled without changing bytes. Extraction now emits `/activation_post_process_5/QuantizeLinear` as an explicit Requantize stage and connects Linear to its result. The existing two-buffer scheduling and integer-only execution are unchanged. The original ONNX and parameter HEX files were checked byte-for-byte against the pre-fix artifacts; only MNIST's extracted description and references were regenerated.

Distinct effects were isolated using the existing MNIST artifacts, CPU ONNX Runtime 1.29.0, precision 32/24, and deterministic inputs:

| Cause | Evidence |
| --- | --- |
| Missing operation (fixed) | Seed 42 previously gave four final differences, maximum nine, with the default optimized runtime. Retaining the post-Flatten conversion removes this semantic omission. |
| Runtime-kernel approximation (oracle policy fixed) | With the conversion present, optimized ORT produced 105 instead of 106 at output index 4. Freezing its optimized graph and exposing boundaries located the difference in `QLinearSoftmax`; an isolated DQ/Softmax/Q graph reproduced it with identical logits. That kernel floors reciprocal output scale to 127. Original operators retain approximately 127.500386. The semantic oracle now uses the unfused original operators, not this substituted approximation. See [ORT's kernel implementation](https://github.com/microsoft/onnxruntime/blob/main/onnxruntime/contrib_ops/cpu/quantization/qlinear_softmax.cc). |
| INT32 bias approximation (retained) | With original operators and seed 42, the first numerical divergence is five one-unit Conv1 quantized values. Replacing only ONNX's floating Conv1 bias with its existing rounded INT32-bias representation removes those differences. Fixed-point requantization versus ideal float64 arithmetic on the integer accumulators gives no differences there; accumulator magnitude is at most 58,338, so overflow is excluded. Subsequent intermediate differences can propagate even when final output agrees. |
| Hardware Softmax approximation (retained) | With seed 0, the logits entering Softmax match ONNX exactly, but two final values differ by one: integer `[0,6,1,0,75,45,1,0,0,0]`, ONNX `[0,6,0,0,74,45,1,0,0,0]`. Using the existing rounded reciprocal 128 instead of 127.500386 reproduces both differences independently, without changing exponential precision. This approximation is shared by hardware and integer references. |

For seeds 1, 42 and 43, corrected integer final outputs exactly match the original unfused ONNX graph. Seed 0 retains the two explained Softmax differences; no tolerance was introduced. Complete Verilator model tests for seed 42 passed against both sources, and all 16 integer-node cases passed. Both complete-model runs measured 4,783,479 cycles. The extra stage is a correctness cost, not a timing optimization. Additional seeds were Python differential checks, not hardware simulations. These sampled results are not a claim of universal bit-exact ONNX equivalence.

Use identical source artifacts, runtime policy and input hashes when reproducing these observations. Exposing intermediate outputs before runtime optimization can change fusions; compare original operators directly or freeze the optimized graph before instrumenting it. Fixing the retained bias or Softmax approximations would require separately justified arithmetic work, not a tolerance or a change made solely to match final outputs.

## Limits

Random vectors test only sampled behavior, with one vector by Make default. No training quality/accuracy evaluation or exhaustive arithmetic proof is implemented by these commands. Generation reports ONNX-versus-integer differences but does not require equality; exact hardware checks use the selected source. Node count truncation and stale files can reduce or invalidate coverage. Shared reference/hardware assumptions can hide errors.

Functional simulation does not establish synthesis success, board pin correctness, timing closure, power/resource suitability, or UART/physical FPGA correctness. The Vivado workflow provides reports and programming, but no automated host/board inference comparison. Use [fpga.md](fpga.md) for those separate stages.
