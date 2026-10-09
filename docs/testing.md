# Test selection and infrastructure

## Choose the smallest useful check

For reference data flow, numerical comparison, and mismatch diagnosis, see [verification](verification.md); for artifact preparation, see [training](training.md).

Run commands from the repository root. Standalone Scala tests usually do not need training or model references. Make targets configure model verification properties through `config.mk`.

| Change/check | Command | Side effects/prerequisites |
| --- | --- | --- |
| One standalone suite | `sbt "testOnly controller.ConvChannelAddressSpec"` | Substitute the fully qualified suite from its package/class declaration |
| Planner or memory connection | `sbt "testOnly generator.ExecutionPlanSpec generator.DirectMemoryReadSpec"` | Standalone generator regression tests |
| Tensor memory | `sbt "testOnly memory.TensorMemoryTest"` | Standalone memory regression tests |
| All operator suites | `make test-operators` | Selects `operators.*` only |
| Scala compilation | `sbt compile` | Compiles production Scala; does not generate FPGA RTL |
| Complete model | `make test-model MODEL=simple_mnist PARALLELISM=1` | Existing extracted model and matching reference vectors required |
| Individual model nodes | `make test-nodes MODEL=simple_mnist PARALLELISM=1` | Existing extracted model and matching reference vectors required |
| One trained model end to end | `make test-single MODEL=simple_mnist PARALLELISM=1` | Trains, extracts, generates references, verifies model and nodes |
| Operator tests plus configured models | `make test MODEL=all PARALLELISM=1` | Retrains each configured model; does not select every Scala suite |
| Every Scala suite | `sbt test` | Model-dependent suites need matching artifacts, references, and JVM properties |

For shared scheduling/storage changes, include affected `generator`, `controller`, and `memory` suites: `make test-operators` does not cover them. Broaden to model verification when integration behavior changes. Configured models may encounter current graph/operator constraints; see [architecture](architecture.md).

## Configuration and prerequisites

- `config.mk` defines model names and defaults: `MODEL=simple_mnist`, `TEST_VECTORS=1`, `PARALLELISM=4`, requantization fractional bits 32, softmax fractional bits 24. Current model execution requires overriding `PARALLELISM=1`.
- `QUANT_MODEL` defaults to `<MODEL>_int8`, except `gan` uses `gan_generator_int8`. `ModelLoader` reads `artifacts/<QUANT_MODEL>/model.json`.
- Make passes model, vector count, parallelism, precision, and verification flags to sbt. Keep precision defaults for model comparison: see [precision and rounding discrepancies](verification.md#precision-and-rounding-discrepancies) for properties not consumed by generated hardware and constant-rounding differences. Direct model-dependent sbt runs must supply equivalent `-D` properties; inspect `config.mk` and `build.sbt` rather than guessing.
- `reference-only` generates vectors from extracted artifacts. `test-model` and `test-nodes` consume existing artifacts and vectors; they do not regenerate either. `reference`, `test-single`, and `test MODEL=all` include training. Avoid these training targets for unrelated Scala changes.
- Python setup is in [README](../README.md) and [requirements](../notes/REQUIREMENTS.md). On macOS, Make defaults to `python3`; activate `.venv` or pass `PYTHON=.venv/bin/python`. Linux/Windows defaults point to the repository virtual environment.
- Direct sbt runs using `testutil/SimulationBackend.scala` default to Treadle; Make passes `SIMULATOR=verilator` by default. Use `SIMULATOR=treadle` for Make or `sbt -Dsimulator=verilator "testOnly <package.Suite>"` for direct sbt. Check whether the selected suite uses the helper. `build.sbt` forwards the simulator property to forked tests.
- Generated outputs include `artifacts/`, `verification/vectors/`, `src/test/resources/models/`, `test_run_dir/`, `generated/`, and sbt build directories. Fix source code and regenerate outputs.

Use `make -n <target> ...` to inspect commands without executing recipes. Report the checks run and any failures or prerequisites that prevented validation.

Prepare references before testing existing models:

```bash
make reference-only MODEL=simple_mnist
make test-model MODEL=simple_mnist PARALLELISM=1
make test-nodes MODEL=simple_mnist PARALLELISM=1
```

`make all` has independent `train-onnx` and `test` prerequisites and can train more than once; under `make -j` they can overlap. Use `train-onnx` followed by reference generation and testing, or the ordered `test-single` recipe. `verify` aliases `test-single`; `verify-model` and `verify-nodes` also retrain via `reference`. `coverage` invokes the `coverageTest` sbt alias, which cleans and runs all Scala suites, not only operators. CI currently runs only `make test-operators`.
