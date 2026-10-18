# Modular Hardware Generation from Neural Network Models

## Contributors

- Mads A. Pedersen
- Victor Z. Ding

## Overview

This project implements a modular hardware generator for neural networks.

Models are trained in PyTorch and exported to ONNX. The ONNX model is then extracted into a hardware-oriented model description which is used by the Scala/Chisel generator to construct synthesizable hardware.

The primary goal is to make the hardware implementation reusable across different neural network models composed of the supported operators, rather than implementing a fixed accelerator for a single model.

The generated hardware uses integer arithmetic, with signed INT8 activations and weights and INT32 accumulation and bias values.

The Make test workflow configures `simple_mnist`, `mnist`, `mlp`, `denoising_cnn`, and `gan`. Training/extraction also supports `small_resnet`, which remains excluded because it needs unsupported residual Add/branch execution. See [supported operators and constraints](docs/architecture.md).

Generated designs are verified against software reference outputs and can be evaluated through FPGA synthesis for functional correctness, timing, resource utilization, and inference performance.

## FPGA Target

The current FPGA target uses the Xilinx Artix-7 family.

FPGA synthesis and implementation are performed using Vivado.

## Development guidance

- [Requirements](notes/REQUIREMENTS.md): toolchain setup and requirements.
- [AGENTS.md](AGENTS.md): concise instructions for coding agents.
- [Training](docs/training.md): models, QAT configuration, ONNX export, and extraction.
- [Verification](docs/verification.md): references, hardware comparison, precision, and debugging.
- [Architecture](docs/architecture.md): source boundaries and current execution constraints.
- [Testing](docs/testing.md): targeted tests, prerequisites, and command side effects.
- [FPGA workflow](docs/fpga.md): Vivado synthesis, board builds, and programming.
- [Model notes](notes/MODELS.md): training details for selected networks.
- [Makefile](Makefile): public workflows; [config.mk](config.mk): shared defaults.
- [training/Makefile](training/Makefile) and [extract/Makefile](extract/Makefile): training/export and extraction/inspection recipes.

Model execution supports batch size 1 and a single tensor chain. `PARALLELISM=1` retains the original executor and remains the Make default. P=2/4 support banked scalar Conv/Linear/MaxPool/sequential lanes, with an explicit scalar stage fallback for Softmax. See [parallel Conv](docs/parallel-conv.md) for shared parameter delivery and measured results.

## Environment

### Python

Create a virtual environment from the repository root:

```bash
python3 -m venv .venv
```

Activate it on macOS/Linux:

```bash
source .venv/bin/activate
```

Install the required Python dependencies:

```bash
make ensure-dependencies
```

or directly:

```bash
pip install -r training/requirements.txt
```

## Model Training and Extraction

Train with quantization-aware training (QAT), export, and extract a model:

```bash
make train-onnx MODEL=simple_mnist
```

Shared defaults are defined in `config.mk`. Override them on the command line, for example `EPOCHS=2 LEARNING_RATE=0.0005`. Training always uses QAT.

The root commands delegate to subsystem Makefiles, which also work independently:

```bash
make -C training MODEL=simple_mnist  # Train and export only
make -C extract MODEL=simple_mnist   # Extract existing exports; never trains
make -C extract ONNX_FILES="artifacts/simple_mnist_int8.onnx"
```

Relative paths (including `PYTHON` and `ONNX_FILES`) are interpreted from the repository root in both forms. Dependency installation remains an explicit `make ensure-dependencies` step. Run `make help`, `make -C training help`, or `make -C extract help` for workflow details.

Inspect the exported ONNX model with:

```bash
make inspect MODEL=simple_mnist
```

The extraction stage converts the exported ONNX model into the representation consumed by the hardware generator.

Generated model artifacts are stored under `artifacts/`. See [training](docs/training.md) for model compatibility, Python-only options, and artifact naming.

## Hardware Generation

Generate the Chisel/RTL implementation for a model with:

```bash
make compile-model MODEL=simple_mnist PARALLELISM=1
```

Parallel execution replicates scalar operator chains at the stage level and shares partitioned activation banks. See [parallel scalar execution](docs/parallel-scalar-execution.md) for supported stages, fallback reports, verification and measured timing. Saved node references also support P=2/4. See [parallel Linear](docs/parallel-linear.md) for neuron partitions, parameter capacity and measured scaling.

The generator constructs the model from reusable implementations of the supported neural-network operators.

Generated hardware should be treated as an output of the generator; the Chisel source is the source of truth.

## Verification

Integer references computed from extracted model data are compared against simulated hardware. The reference generator also executes ONNX Runtime but does not compare its result with the integer result. See [verification](docs/verification.md) for the exact scope and numerical limitations.

### Operator tests

Run the standalone operator tests:

```bash
make test-operators
```

### Model-level test

Run the generated top-level model test:

```bash
make reference-only MODEL=simple_mnist
make test-model MODEL=simple_mnist PARALLELISM=1
```

### Node-level verification

Verify the generated operators of a model individually using existing reference vectors:

```bash
make test-nodes MODEL=simple_mnist PARALLELISM=1
```

### Full test for one model

Retrain and extract the model, then run reference generation, model-level verification, and node-level verification:

```bash
make test-single MODEL=simple_mnist PARALLELISM=1
```

### Full test suite

Run operator tests and all models configured in `config.mk` (including retraining). Current graph/operator constraints may limit which models execute successfully:

```bash
make test MODEL=all PARALLELISM=1
```

This target does not select every Scala suite. For controller, memory, and standalone generator tests, use the targeted commands in [docs/testing.md](docs/testing.md). Choose validation based on the affected behavior.

## Physical Mini verification

```bash
make verify-uart MODEL=mnist
make fpga-verify MODEL=mnist PARALLELISM=4
make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4"
```

The EmbedFire Shengteng Mini is the default and sole physical board target.
Full workflows build once, check identity/timing, program SRAM and compare every
trusted reference vector exactly over UART. Sweeps continue after failures and
write Markdown, JSON and CSV reports under `build/fpga-verification/`.
See [FPGA workflow](docs/fpga.md) for port selection, recovery, reports and a small
smoke test before requesting an unattended programming campaign.

## Quantization

The hardware flow is designed around integer inference.

The current generated hardware uses:

- signed INT8 activations
- signed INT8 weights
- INT32 biases
- INT32 accumulation

Quantization information exported through ONNX is used during extraction and hardware generation, including requantization parameters required between operators.

## Project Structure

- `src/main/scala/` — Chisel/Scala hardware generator and operator implementations
- `src/main/resources/` — resources used by Chisel BlackBoxes
- `src/test/scala/` — hardware and generator tests
- `training/` — PyTorch model training and ONNX export
- `verification/` — software reference generation and verification data
- `artifacts/` — generated model artifacts
- `docs/architecture.md` — generator architecture and module boundaries
- `docs/testing.md` — testing and verification details

## Additional Commands

Generate reference vectors from existing extracted artifacts without retraining:

```bash
make reference-only MODEL=simple_mnist
```

Run coverage (cleans sbt outputs and runs every Scala suite; model suites need artifacts, references, and matching properties):

```bash
make coverage
```

Remove generated artifacts, references, Scala/RTL build outputs, and all Vivado build outputs:

```bash
make clean
```

Remove generated artifacts, build outputs, and downloaded datasets:

```bash
make clean-all
```
