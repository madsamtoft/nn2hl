# Project instructions

Generate reusable Chisel hardware from quantized PyTorch/ONNX models using supported operators. Keep model-specific behavior in model data rather than hardcoding workloads.

## Source map

- `src/main/scala/`: hardware and generator; see `docs/architecture.md` for boundaries.
- `src/main/resources/`: BlackBox resources.
- `src/test/scala/`: Scala/Chisel tests; see `docs/testing.md` for test selection.
- `training/`: training, ONNX export, quantization, and compatibility entry points; `training/Makefile` owns training/export recipes and shared Python dependency setup.
- `extract/`: ONNX extraction and inspection implementation; `extract/Makefile` owns extraction/inspection recipes.
- `verification/`: software references and comparison data.
- `Makefile`, `config.mk`: public workflow orchestration, shared defaults, and model naming. Keep subsystem recipes in their sub-Makefiles; run Python from the repository root to preserve relative paths/imports.
- `vivado/`: FPGA automation; see `docs/fpga.md`.

## Working rules

- Make the smallest complete change; follow existing patterns and avoid unrelated refactors.
- Read only relevant context: architecture for module boundaries, testing for test selection/infrastructure, README for environment setup.
- Search source directories first. Inspect generated artifacts only when diagnosing generation or verification; fix their source rather than editing outputs.
- Run the narrowest relevant tests. Broaden validation when shared behavior changes; avoid retraining models for standalone tests.
- Current model execution requires batch size 1 and a single tensor chain. `PARALLELISM=1` remains the default; P=2/P=4 use banked scalar execution with a scalar Softmax fallback. See architecture for configuration limits before extending support.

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

Load the matching `SKILL.md` only for the current task; read supporting references/examples only as needed. Start with one skill and add another only when the investigation crosses its boundary. Project constraints and measured tool outputs take precedence over generic skill advice.

| Task | Skill |
| --- | --- |
| Add a supported neural-network operator | [`add-operator`](.agents/skills/add-operator/SKILL.md) |
| Hardware/software numerical mismatch | [`debug-reference-mismatch`](.agents/skills/debug-reference-mismatch/SKILL.md) |
| Review Chisel elaboration, inferred hardware structure, or obsolete module boundaries | [`review-chisel-inference`](.agents/skills/review-chisel-inference/SKILL.md) |
| Trace a reported critical path or timing regression back to Chisel | [`analyze-timing`](.agents/skills/analyze-timing/SKILL.md) |
| Interpret Vivado timing, utilization, methodology, or QoR reports | [`vivado-analysis`](.agents/skills/vivado-analysis/SKILL.md) |
| Synthesis strategy, RTL structure, or RAM/ROM/DSP inference | [`vivado-synth`](.agents/skills/vivado-synth/SKILL.md) |
| Placement, routing, congestion, or physical optimization | [`vivado-impl`](.agents/skills/vivado-impl/SKILL.md) |
| Iterative FPGA timing closure across constraints and implementation | [`vivado-timing-closure`](.agents/skills/vivado-timing-closure/SKILL.md) |

Report interpretation alone does not require implementation or a full FPGA build. See `src/main/AGENTS.md`, `src/test/AGENTS.md`, and `vivado/AGENTS.md` for workflow-specific guidance. Skills mentioned by another skill are not necessarily installed; check availability before invoking them and do not install dependencies automatically.
