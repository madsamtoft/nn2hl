# Current development work

Implemented: single-chain P=1/2/4 execution, banked scalar Conv/Linear/MaxPool,
scalar Softmax fallback, chaining/views, strict references, production UART/PLL
integration and the Mini verification runner. These are not new implementation
tasks. Their evidence has different scopes; see [architecture](architecture.md),
[testing](testing.md) and [FPGA validation status](fpga.md#physical-validation-status).

## Next validation tasks

1. Run the new automation's first fresh Mini Vivado build and single-configuration
   physical smoke test. Software/mocked checks do not establish this result.
   Request an unattended sweep explicitly only after reviewing the smoke report.
2. Inventory matching existing artifacts/references for MLP, denoiser and GAN
   generator. Establish node/model P=1, then P=2/4 comparisons without overwriting
   trusted baselines. Classify unsupported graphs, capacity and timing failures.
3. Produce thesis comparisons from matching source/model/reference/tool identities.
   Preserve cycle boundaries, routed resources, clock/constraints and raw logs.
   Keep UART host timing separate from model execution cycles. Export ignored
   local evidence to a documented archive location.
4. Validate the hosted CI/cold-cache environment. **Dependency gap:** the Python
   setup action installs CI requirements that omit pyserial, although UART tests
   import it. Fix/test that separately; [requirements](requirements.md) gives the
   local workaround. No CI behavior changed during documentation maintenance.

## Deferred scope

P=8 has historical functional evidence but failed routed 100 MHz setup timing;
P=16 has structural evidence only. Further scaling/timing closure requires an
explicit request. Residual graphs/Add, new operators, memory redesign and
arithmetic changes are separate tasks. Preserve exact comparison and protocol
contracts rather than relaxing them to expand reported support.

Original completed milestones, rejected candidates and numerical baselines are
retained in [the archived roadmap](archive/development-roadmap-2026-10-17.md).
Its proposed next steps are historical, not current authorization.

## Cleanup ownership

`make clean` is a deliberate reset across **all models and P values**, independent
of `MODEL`, `QUANT_MODEL`, `PARALLELISM` and output-path overrides. Generated
training results and trusted/failing references will be lost. Export any evidence
you intend to keep outside these owned trees first. No build, training environment,
sbt, Docker or Vivado invocation is needed: cleanup uses system `python3`'s standard
library and Git. Git identifies permanent fixtures, including staged files and
fixtures inside otherwise generated trees. Cleanup fails closed without worktree
metadata; source archives without Git metadata require manual cleanup.

The audited producers and their repository-owned outputs are:

| Output location | Producers / generated content removed |
| --- | --- |
| `artifacts/` | `training/train.py`, tasks/export; QAT `.pt`/checkpoints, old `.pth`, quantized ONNX, export manifests and interrupted manifest temporaries; `extract/` writes per-ONNX-stem `model.json`, quantization, parameters/HEX and `operators.txt`; benchmark artifacts also live here |
| `verification/vectors/` | Integer and `onnx/` reference cohorts, inputs/outputs, per-node vectors, debug ONNX, provenance manifests, hashes and in-progress markers |
| `src/test/resources/models/` | Generated CI model fixtures from `ci/generate_models.py`; tracked fixtures remain |
| `generated/` | Standalone and FPGA model RTL, FIRRTL/annotations, clock metadata, RTL/elaboration identities, content-addressed `parameters/linear/`, `parameters/conv/` and bounded `parameters/rom/` partitions |
| `target/` | sbt classes/JARs, incremental compilation, Zinc, streams, logs, test/coverage reports and CI suite discovery |
| `project/target/`, `project/project/` | sbt meta-build compilation/caches, including nested `project/target/`; tracked build definitions remain |
| `test_run_dir/` | ChiselTest/Verilator emitted RTL, native simulator builds, waves and test outputs |
| `build/` | All campaigns and custom report roots, FPGA RTL/projects/results/UART traces, summaries/JSON/CSV/Markdown, identities/receipts, stale campaign lock; CI staged/debug ONNX, fixture archives/comparison/results; `test-memory/` and `conv-channel-address/` HEX |
| `vivado/build/` | All models/P/parts/tops, persistent `.xpr` projects, `.runs`/`.cache`/IP products, signatures/receipts, PLL and clock simulation outputs, synthesis/route checkpoints, bitstreams/binaries/reports/logs; legacy non-project `board/` and `ooc/` results |
| `vivado/messages/` | Legacy latest-run message captures (current captures are inside the build root) |
| `.bsp/`, `.bloop/`, `.metals/` | Project Scala build-server/compiler metadata |
| Project-local `__pycache__/`, `.pytest_cache/`, `.mypy_cache/`, `.ruff_cache/`, `.pyc`/`.pyo` | Python tooling/import caches; environments, datasets and tool/user directories are excluded from discovery |
| Project-local `.Xil/` | Vivado scratch caches, including hidden/nested invocation locations |
| Root and `vivado/` invocation files | `clockInfo.txt`, `tight_setup_hold_pins.txt`, `vivado.log`/`.jou`/`.str`, `vivado_pid*.str`, `vivado_*.backup.log`/`.jou`, JVM `hs_err_pid*.log`/`replay_pid*.log` |

The old root target removed only test-model/simulation/sbt/generated outputs and
one selected marked Vivado tree. It retained trained/extracted models, references,
other Vivado configurations, campaign evidence, latest messages and hidden caches;
its recursive deletion of test models also failed to protect tracked fixtures.

Ownership is centralized in `scripts/clean.py`, using fixed repository-relative
paths. The root target does not load Vivado configuration, so obsolete local board
settings cannot block a reset. It invokes cleanup once, with no recursive Make or
build dependencies. Mixed cleanup/build goals are rejected, including under `-j`;
`make -j clean clean-all` performs one reset including datasets. Use two commands
for cleanup followed by regeneration.

Tracked files, nested Git history, `.gitkeep` and README files are preserved,
including in output parents; their directories remain when needed. Sources,
`vivado/rtl/`, XDC/Tcl (including production `clocking/async_io.tcl`), configuration,
dependency manifests, documentation, untracked user notes, installed tools and
virtual environments remain. `data/` is retained unless `clean-all` is explicitly
requested. Symlinks at output locations are unlinked without traversing targets;
symlink parents cause a preflight failure. Deletions use directory descriptors
with no-follow opens on macOS/Linux, and permission/deletion errors propagate.
Scoped `fpga-clean` shares that deletion protection and requires a marked project
strictly below `build/` or `vivado/build/`.

Explicit arbitrary destinations cannot safely be classified by their names:
`training.train --output-dir`, extraction beside arbitrary `ONNX_FILES`, custom
`FPGA_RTL_DIR`/`FPGA_MESSAGE_DIR`, and `fpga_uart --trace/--diagnostic` can write
elsewhere. Keep custom outputs below `artifacts/`, `generated/`, `build/` or
`vivado/build/` to include them in a reset. Cleanup never follows a manifest to
delete arbitrary paths or sweeps the repository for `.hex`/HDL/Tcl extensions.
No such custom outputs were found outside owned locations in this checkout.
Extraction and Scala reference/test helpers also use OS temporary directories
(`onnx-extract-*`, `nn2hl-reference-*`, `quantization-transition-*`); normal paths
remove them in `finally`/context managers. Interrupted OS-temporary leftovers are
outside repository ownership, are not used as build inputs, and are left to the
OS/user. Dependency download caches and Docker installation/user volumes are
inputs and intentionally retained.

Preview: `make -n clean` describes the reset and prints its single command;
`python3 -B scripts/clean.py --preview` lists existing owned locations. Normal
incremental training/build/preparation behavior is unchanged. After a reset,
`make fpga-verify MODEL=gan PARALLELISM=1` or the README's `fpga-sweep` command
prepares missing ONNX/JSON/HEX/references and fresh RTL/projects before building,
programming SRAM and verifying. `verify-uart` still never prepares or programs.
