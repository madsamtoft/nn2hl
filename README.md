# Modular Hardware Generation from Neural Network Models

## Contributors

- Mads A. Pedersen
- Victor Z. Ding

## Overview

This project implements a modular hardware generator for neural networks.

Models are trained in PyTorch and exported to ONNX. The ONNX model is then extracted into a hardware-oriented model description which is used by the Scala/Chisel generator to construct synthesizable hardware.

The primary goal is to make the hardware implementation reusable across different neural network models composed of the supported operators, rather than implementing a fixed accelerator for a single model.

The generated hardware uses integer arithmetic, with signed INT8 activations and weights and INT32 accumulation and bias values.

Initial workloads include small neural networks such as MNIST classifiers and image-processing models.

Generated designs are verified against software reference outputs and can be evaluated through FPGA synthesis for functional correctness, timing, resource utilization, and inference performance.

## FPGA Target

The current FPGA target uses the Xilinx Artix-7 family.

FPGA synthesis and implementation are performed using Vivado.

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

Train and export a model:

```bash
make train-onnx MODEL=simple_mnist
```

The training configuration, including dataset, batch size, epochs, learning rate, and other defaults, is defined through the Makefile configuration.

Inspect the exported ONNX model with:

```bash
make inspect MODEL=simple_mnist
```

The extraction stage converts the exported ONNX model into the representation consumed by the hardware generator.

Generated model artifacts are stored under `artifacts/`.

## Hardware Generation

Generate the Chisel/RTL implementation for a model with:

```bash
make compile-model MODEL=simple_mnist
```

The hardware parallelism can be configured when generating a model:

```bash
make compile-model MODEL=simple_mnist PARALLELISM=4
```

The generator constructs the model from reusable implementations of the supported neural-network operators.

Generated hardware should be treated as an output of the generator; the Chisel source is the source of truth.

## Verification

Reference outputs are generated from the software model and compared against the generated hardware implementation.

### Operator tests

Run the standalone operator tests:

```bash
make test-operators
```

### Model-level test

Run the generated top-level model test:

```bash
make test-model MODEL=simple_mnist
```

### Node-level verification

Verify the generated operators of a model individually:

```bash
make test-nodes MODEL=simple_mnist
```

### Full test for one model

Run reference generation, model-level verification, and node-level verification:

```bash
make test-single MODEL=simple_mnist
```

### Full test suite

Run operator tests and all supported models:

```bash
make test MODEL=all
```

Use the narrowest relevant test during development and the full suite when changes affect shared generator infrastructure or multiple operators.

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

Generate reference vectors without retraining:

```bash
make reference-only MODEL=simple_mnist
```

Run coverage:

```bash
make coverage
```

Remove generated artifacts and build outputs:

```bash
make clean
```

Remove generated artifacts, build outputs, and downloaded datasets:

```bash
make clean-all
```