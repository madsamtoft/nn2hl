# Project instructions

Generate reusable Chisel hardware from quantized PyTorch/ONNX models using supported operators. Keep model-specific behavior in model data rather than hardcoding workloads.

## Source map

- `src/main/scala/`: hardware and generator; see `docs/architecture.md` for boundaries.
- `src/main/resources/`: BlackBox resources.
- `src/test/scala/`: Scala/Chisel tests; see `docs/testing.md` for test selection.
- `training/`: training, ONNX export, quantization, and extraction entry points.
- `extract/`: ONNX extraction and inspection implementation.
- `verification/`: software references and comparison data.
- `Makefile`, `config.mk`: commands, defaults, and model naming.
- `vivado/`: FPGA automation; see `docs/fpga.md`.

## Working rules

- Make the smallest complete change; follow existing patterns and avoid unrelated refactors.
- Read only relevant context: architecture for module boundaries, testing for test selection/infrastructure, README for environment setup.
- Search source directories first. Inspect generated artifacts only when diagnosing generation or verification; fix their source rather than editing outputs.
- Run the narrowest relevant tests. Broaden validation when shared behavior changes; avoid retraining models for standalone tests.
- Current model execution requires `PARALLELISM=1`, batch size 1, and a single tensor chain. See architecture before extending these constraints.

## Common commands

- Train/export/extract: `make train-onnx MODEL=<name>`
- Generate FPGA RTL from existing artifacts: `make compile-model MODEL=<name> PARALLELISM=1`
- Standalone suite: `sbt "testOnly <package.Suite>"`
- Operator suites: `make test-operators`
- Existing model verification (prepare vectors with `make reference-only MODEL=<name>` first): `make test-model MODEL=<name> PARALLELISM=1`
- Retrain and verify one model: `make test-single MODEL=<name> PARALLELISM=1`

Command side effects, broader checks, and configuration are documented in `docs/testing.md`.

## Context

- Read `docs/architecture.md` when changing architecture or module boundaries.
- Read `docs/testing.md` when adding or changing test infrastructure.
- Read `docs/training.md` for training/export/extraction workflows.
- Read `docs/verification.md` for reference generation, integer comparison, and precision limitations.

## Skills

- Use `$analyze-timing` when investigating Vivado timing, critical paths, WNS, or timing regressions.
- Use `$debug-reference-mismatch` when hardware outputs differ from software reference values.
- Use `$add-operator` when adding support for a new neural-network operator.
