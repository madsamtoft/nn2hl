# Project instructions

Generate reusable Chisel hardware from quantized PyTorch/ONNX data; keep
workload-specific behavior in artifacts, never hardcode models.

## Contracts

- `training/`: QAT/export; `extract/`: ONNX extraction; `verification/`: software
  references/provenance. Subsystem Makefiles own recipes; root `Makefile`/`config.mk`
  orchestrate them. Run Python from repo root.
- Under `src/main/scala/`: `model/` loads data, `generator/` plans/schedules,
  `control/` traverses, `memory/` owns storage, `operators/` owns scalar arithmetic,
  `interfaces/` and `stream/` transport. Before changing ownership, consult
  relevant [architecture](docs/architecture.md) s
  
  
  
  
  
  ections.
- Preserve two-buffer ownership, RAM response/commit semantics, valid/ready
  acceptance, stable stalled payload, masks/last, integer-exact arithmetic,
  quantization, rounding and saturation.
- Batch size 1, single tensor chain. P=1 default; P=2/4 use banked scalar lanes
  with scalar Softmax fallback. P=8 simulation and higher-P structural coverage
  do not establish physical support.
- Sole board boundary: `ShengtengMiniTop`, 50→100 MHz PLL, lock/reset around
  internal `FPGATop`. Preserve Mini UART pins and `vivado/clocking/async_io.tcl`;
  require evidence for clock/reset/pin/CDC constraint changes.

## Discovery and edits

- Search likely component paths first: scoped `rg --files -g '*Name*'`, then
  `rg -l` for candidates or `rg -n` for sections. Inspect implementation before
  editing; expand to callers/interfaces/tests as needed. Tests: `src/test/scala/`
  and `tests/`. Read applicable nested AGENTS in `src/main/`, `src/test/`, `vivado/`.
- Honor ignore rules; avoid broad `--hidden`, `-uuu` and recursive dumps.
  Generated/evidence roots: `build/`, `vivado/build/`, `generated/`, `target/`,
  `test_run_dir/`, `artifacts/`, `verification/vectors/`. Search these explicitly
  when relevant. Scope skill searches to `.agents/skills/<name>/`.
- Docs are on demand by section, not a startup checklist. Reuse earlier reads.
  For large files/logs, locate headings/errors, then read bounded sections.
  Capture verbose output outside source trees; report failures and exit status.
- Preserve user changes; use focused patches and existing modules. Edit sources,
  not generated outputs. Do not overwrite failure evidence, casually regenerate
  trusted references, weaken assertions or hide failures via legacy compatibility.
  Avoid unrelated refactors, redundant reports and temporary source-tree files.

## Verification

- Production Scala: `sbt compile`; controller/memory/generator: focused `testOnly`;
  operators: `make test-operators`; saved models/nodes: `make test-model`/`test-nodes`;
  Python: `python3 -B -m ci.run_python`. Model checks need matching artifacts and
  strict manifests. Avoid standalone retraining; broaden for shared behavior.
  Consult [testing](docs/testing.md) sections for suite/provenance details.
- Use relevant [FPGA workflow](docs/fpga.md) sections for synthesis/timing checks.
  Compilation, simulation, routed timing and physical inference are distinct
  evidence; report executed checks, failures and limits.
- SRAM programming needs authorized scope; flash programming and unattended
  programming sweeps need explicit authorization.

Load only the matching [skill](.agents/skills/) and needed references; add another
when crossing its boundary. Project constraints/measured evidence take precedence.
Ordinary Scala edits need no Vivado skill; report interpretation needs no build.
Do not install dependencies implicitly. Setup: [requirements](docs/requirements.md).
