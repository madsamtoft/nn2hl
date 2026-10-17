# CI regression coverage

`.github/workflows/tests.yml` runs on pushes to `main`, pull requests targeting `main`, and explicit manual dispatch. Other branch pushes do not start it. Push and PR branch filters follow [GitHub's documented event semantics](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow). Older runs are cancelled only for PR updates; main pushes are not cancelled by this workflow.

## Jobs and coverage

| Job | Selection | Coverage |
| --- | --- | --- |
| Python regressions and deterministic fixtures | `python -m ci.run_python` | Original baseline: 8 discovered modules, 43 cases: extraction, inspection, export manifests, Make orchestration, synthetic QAT training/export, integer/ONNX references, quantization transitions, CI failure guards |
| Scala and Chisel unit/integration tests | `python -m ci.run_scala unit` | Every registered unit suite, including bounded load/drain failure regressions in `testutil.TensorTransferSpec`; actual case counts come from JUnit |
| Generated model and node verification | Five `ci.run_scala model` invocations | Loader, every expanded node and complete model. Chain/integer runs at P=1/2/4; chain/ONNX and Softmax/integer run at P=1. Each invocation includes ordinary and deterministic-stress complete-model tests using the same two saved vectors |

All compiled Scala suite classes are classified in `ci/scala-suites.json`. `sbt ciDiscover` supplies compiled `Test / definedTests`; added, renamed, removed or unclassified suites fail the inventory check. Each invocation removes stale JUnit reports and requires exactly the selected suite names, positive case counts, complete case records, and no failures/errors/skips. Node test counts must equal the expanded model graph; complete-model reports must contain both the ordinary and stress cases. Unit case counts above are the observed baseline, not an excuse to skip newly added tests. Python discovery visits every `test_*.py` module in tests/ and verification/, requires nonzero cases in each, and rejects skips, expected failures and failures.

## Artifacts without model training

The Python job generates all required artifacts with `python -m ci.generate_models`, using NumPy/ONNX graph construction and the production extractor. No checkpoints, local model artifacts, datasets, network dataset downloads or training commands are used for hardware fixtures. The produced archive is uploaded once and downloaded into the two hardware jobs; numerical reports and JUnit results are retained separately.

Four fixtures are copied to the previously missing `src/test/resources/models/` locations:

- `simple_mnist_int8`: a synthetic 28×28 Conv/Flatten/Linear planner fixture with ten outputs; it is not the trained production model.
- `tiny_conv_int8`: 4×4 input, one 2×2 filter, bias and stored requantized results.
- `shared_conv_int8`: two convolution layers with different shapes/stride/padding for shared traversal and restart checks.
- `channel_address_int8`: two output channels exercising spacing 16 and gaps in physical writes.

Two separate models under `artifacts/ci_*` drive hardware node/model verification. `ci_chain_int8` covers Conv, fused ReLU, MaxPool, Flatten, an explicit quantization transition, Reshape, Linear, Tanh and Softmax. `ci_softmax_int8` isolates the documented reciprocal-scale approximation. Fixture coefficients/scales are explicit and deterministic; the generator does not modify production model definitions. Fixture-generation tests compare complete generated file contents across fresh temporary directories.

References are generated with seed 42 and two vectors at requantization F=32 and Softmax F=24. The integer chain runs at P=1/2/4; other model selections run at P=1. Both reference directories use the original ONNX graph with `ORT_DISABLE_ALL` for the semantic oracle. Before simulation, `ci.check_references` checks manifests, artifact/parameter hashes, source/mode/precision/seed, nonempty input/output files for every expanded node, and identical inputs across modes. Missing node vectors now also fail the Scala suite directly.

Integer references remain the primary exact hardware test. The chain also passes exact ONNX output verification. The separate Softmax fixture runs hardware against integer references; both integer and ONNX software outputs are compared element by element with the reviewed arrays in ci/check_references.py. Expected differences are two elements in vector 0 and one in vector 1, each one unit. A change anywhere in either output fails; there is no tolerance, blanket expected-failure flag or `continue-on-error`. The Python report prints both arrays so the approximation remains visible.

CI and ordinary Scala node/model verification now share
`verification.reference.provenance`. Generated manifests must contain v2
artifact identities, explicit indices and model/node HEX hashes. Both reference
sources pass strict validation before CI compares their outputs; CI has no
legacy opt-in. This identity check does not replace the reviewed numerical
difference policy. See [provenance and legacy compatibility](verification.md#provenance-preflight-and-legacy-compatibility).

## Toolchain and simulator

Composite actions share setup logic and cache sbt, pip downloads and the Verilator installation. CI uses Ubuntu 24.04, Java 17, project-pinned sbt/Scala/Chisel/ChiselTest, Python 3.12 and Verilator 5.044 with Clang. ci/requirements.txt pins the numerical oracle versions; ci/training-requirements.txt pins CPU PyTorch/torchvision for Python training-functionality tests. Runtime/transitive packages are checked with `pip check` and recorded by `pip freeze`.

Every Chisel CI suite selects Verilator explicitly through the shared selector, including callers without a backend annotation. The split-build compatibility overrides are retained. SimulationBackendSpec supplies a conflicting splitting request, checks registered hardware behavior and verifies `VM_PARALLEL_BUILDS = 0` in the native generated classes Makefile. Scala suites execute serially to avoid shared pseudo-random state and simulator-directory races. The existing fixed-seed random helper remains unchanged.

Python's training-functionality tests intentionally execute a tiny QAT epoch using nine synthetic samples for supported training tasks and export to temporary directories. They validate training code; they do not train hardware fixtures or download MNIST. Obsolete FP32/`--qat` switches and automatic resource-mirroring assumptions in tests were updated to the current QAT-only API and extractor boundaries. Compatibility entry points and rejection of non-QAT manifests remain tested.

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

Each model invocation writes reports to `build/ci-results/model-<model>-<source>-p<P>/`, so parallelism comparisons are preserved. Complete-model stress coverage, schedule seeds and local P=1/2/4 results are documented in [functional robustness](functional-robustness.md).

## Initial local validation record

Validation used isolated source-only copies with no pre-existing model artifacts, test resources, vectors or build output. Python: 43/43 passed. Scala unit/integration: 145/145 across all 29 suites passed. Generated-model selections: 13/13 chain/integer, 13/13 chain/ONNX and 3/3 Softmax/integer passed. Both complete chain runs measured 297 cycles for the first vector and 296 for the second; Softmax measured 435/434. These include setup/input/compute/output at the tensor interface, excluding compilation and UART.

All numerical preflight checks passed. The same fixture archive command used by CI was executed, restored into another empty directory and checked against all artifact/parameter/reference hashes. Actionlint 1.7.7 accepted tests.yml; Python tests also checked triggers, job structure, suite inventory drift, missing/empty/skipped/failed reports, fixture repeatability, compatibility entry points and rejection of changes at every known-Softmax output position. `git diff --check` passed.

The local machine uses Java 17, Verilator 5.044 and the pinned numerical libraries, but macOS/Python 3.13 rather than the hosted Ubuntu/Python 3.12 environment. The hosted workflow and a cold-cache Linux Verilator build have not been executed locally; their first GitHub run remains the platform validation. Primary Python numerical dependencies are pinned; transitive dependencies and runner-provided compiler patch versions are logged rather than fully locked.
