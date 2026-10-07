# Testing and verification

## Choose the smallest useful check

Run commands from the repository root. Standalone Scala tests usually do not need training or model references. Make targets configure model verification properties through `config.mk`.

| Change/check | Command | Side effects/prerequisites |
| --- | --- | --- |
| One standalone suite | `sbt "testOnly controller.ConvChannelAddressSpec"` | Substitute the fully qualified suite from its package/class declaration |
| Planner or memory connection | `sbt "testOnly generator.ExecutionPlanSpec generator.DirectMemoryReadSpec"` | Standalone generator regression tests |
| Tensor memory | `sbt "testOnly memory.TensorMemoryTest"` | Standalone memory regression tests |
| All operator suites | `make test-operators` | Selects `operators.*` only |
| Scala compilation | `sbt compile` | Compiles production Scala; does not generate FPGA RTL |
| Complete model | `make test-model MODEL=simple_mnist PARALLELISM=1` | Existing extracted model required; regenerates reference vectors |
| Individual model nodes | `make test-nodes MODEL=simple_mnist PARALLELISM=1` | Existing extracted model required; regenerates reference vectors |
| One trained model end to end | `make test-single MODEL=simple_mnist PARALLELISM=1` | Trains, extracts, generates references, verifies model and nodes |
| Operator tests plus configured models | `make test MODEL=all PARALLELISM=1` | Retrains each configured model; does not select every Scala suite |
| Every Scala suite | `sbt test` | Model-dependent suites need matching artifacts, references, and JVM properties |

For shared scheduling/storage changes, include affected `generator`, `controller`, and `memory` suites: `make test-operators` does not cover them. Broaden to model verification when integration behavior changes. Configured models may encounter current graph/operator constraints; see `architecture.md`.

## Configuration and prerequisites

- `config.mk` defines model names and defaults: `MODEL=simple_mnist`, `TEST_VECTORS=1`, `PARALLELISM=4`, requantization fractional bits 32, softmax fractional bits 24. Current model execution requires overriding `PARALLELISM=1`.
- `QUANT_MODEL` defaults to `<MODEL>_int8`, except `gan` uses `gan_generator_int8`. `ModelLoader` reads `artifacts/<QUANT_MODEL>/model.json`.
- Make passes model, vector count, parallelism, precision, and verification flags to sbt. Direct model-dependent sbt runs must supply equivalent `-D` properties; inspect `config.mk` and `build.sbt` rather than guessing.
- `reference-only`, `test-model`, and `test-nodes` reuse extracted artifacts. `reference`, `test-single`, and `test MODEL=all` include training. Avoid these training targets for unrelated Scala changes.
- Python setup is in `../README.md`. On macOS, Make defaults to `python3`; activate `.venv` or pass `PYTHON=.venv/bin/python`. Linux/Windows defaults point to the repository virtual environment.
- Tests using `testutil/SimulationBackend.scala` default to Treadle. Native Verilator is optional; check the suite and forked JVM property forwarding before choosing it.
- Generated outputs include `artifacts/`, `verification/vectors/`, `src/test/resources/models/`, `test_run_dir/`, `generated/`, and sbt build directories. Fix source code and regenerate outputs.

Use `make -n <target> ...` to inspect commands without executing recipes. Report the checks run and any failures or prerequisites that prevented validation.
