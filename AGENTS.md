# Project instructions

Generate reusable Chisel hardware from quantized PyTorch/ONNX model data.
Keep workload-specific behavior in artifacts, never hardcode models.

## Boundaries and invariants

- `training/` owns QAT/export; `extract/` owns ONNX extraction; `verification/`
  owns software references and strict provenance. Subsystem Makefiles own their
  recipes; root `Makefile`/`config.mk` orchestrate them. Run Python from repo root.
- `src/main/scala/model/` loads data; `generator/` plans stages and scheduling;
  `control/` owns traversal; `memory/` owns tensor/parameter storage;
  `operators/` owns arithmetic; `interfaces/` and `stream/` own transport.
  See [architecture](docs/architecture.md) before changing boundaries.
- Preserve two-buffer ownership, RAM response/commit semantics, valid/ready
  acceptance, stable stalled payload, lane masks and final-beat metadata.
  Preserve integer-exact arithmetic, quantization, rounding and saturation.
- Execution requires batch size 1 and a single tensor chain. P=1 is default;
  P=2/4 use banked scalar lanes with scalar Softmax fallback. Existing P=8
  simulation and higher-P structural coverage do not establish physical support.
- `ShengtengMiniTop` owns the sole physical board boundary, with 50 MHz input,
  PLL-generated 100 MHz domain and lock/reset handling around internal `FPGATop`.
  Preserve Mini UART pins and production `vivado/clocking/async_io.tcl`; require
  evidence before changing clock, reset, pin or CDC constraints.

## Working and verification rules

- Inspect relevant implementation first; preserve user changes. Make minimal,
  focused patches using existing modules and explicit hardware behavior.
  Avoid unrelated architectural refactors and unnecessary abstraction layers.
- Edit sources rather than generated outputs. Do not casually regenerate trusted
  references, overwrite failure evidence, weaken assertions or enable legacy
  compatibility to conceal a failure.
- Choose checks using [testing](docs/testing.md): `sbt compile` for production
  Scala compilation; focused `testOnly` suites for controller/memory/generator
  changes; `make test-operators` for operators; `make test-model`/`test-nodes`
  for saved-model comparisons; `python3 -B -m ci.run_python` for Python tooling.
  Model tests require matching artifacts and strict manifests; avoid retraining
  for standalone changes. Broaden only when shared behavior changes.
- Use [FPGA operation](docs/fpga.md) for synthesis/timing checks. Simulation,
  routed timing and physical inference are separate evidence. Report executed
  checks, failures and limits; never claim an unexecuted verification.
- SRAM programming changes device state: perform it only within the user's
  authorized scope. Persistent flash programming requires explicit authorization.
  Do not launch an unattended programming sweep without an explicit request.
- Keep documentation focused; avoid generating redundant reports or temporary
  files in source directories. Setup belongs in [requirements](docs/requirements.md).

## Skills

Load only the matching skill and needed references. Start with one; add another
when the task crosses its boundary. Measured evidence and project constraints
outweigh generic advice. Ordinary Scala edits do not require a Vivado skill.

| Task | Skill |
| --- | --- |
| Add a supported operator | [add-operator](.agents/skills/add-operator/SKILL.md) |
| Hardware/reference mismatch | [debug-reference-mismatch](.agents/skills/debug-reference-mismatch/SKILL.md) |
| Chisel elaboration/hardware structure review | [review-chisel-inference](.agents/skills/review-chisel-inference/SKILL.md) |
| Trace critical paths to Chisel | [analyze-timing](.agents/skills/analyze-timing/SKILL.md) |
| Interpret Vivado reports | [vivado-analysis](.agents/skills/vivado-analysis/SKILL.md) |
| Synthesis and resource inference | [vivado-synth](.agents/skills/vivado-synth/SKILL.md) |
| Placement/routing optimization | [vivado-impl](.agents/skills/vivado-impl/SKILL.md) |
| Authorized iterative timing closure | [vivado-timing-closure](.agents/skills/vivado-timing-closure/SKILL.md) |

Report interpretation alone does not require a build. Nested instructions apply
to [generation](src/main/AGENTS.md), [tests](src/test/AGENTS.md) and
[Vivado](vivado/AGENTS.md). Check optional skill/tool availability; do not install
dependencies implicitly.
