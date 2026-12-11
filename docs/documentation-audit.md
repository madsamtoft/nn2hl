# Documentation inventory and cleanup record

Scope: README, root/nested agent guidance, every original `docs/` document,
requirements/model/development notes, Make help and documentation references.
Inventory recorded before editing on 2026-10-18. Archive entries preserve
historical observations; they are not current operating instructions.

## Original docs inventory

| Original document | Decision | Destination / information retained |
| --- | --- | --- |
| `docs/architecture-audit-inventory.md` | Remove | architecture.md and the source tree; its superseded class/file listing contains no unique measured results |
| `docs/architecture-audit.md` | Archive | `docs/archive/architecture-audit.md`; measurements and original experiment scope retained |
| `docs/architecture.md` | Update | `docs/architecture.md` |
| `docs/banked-activation-memory.md` | Archive | `docs/archive/banked-activation-memory.md`; measurements and original experiment scope retained |
| `docs/cdc-uart-audit.md` | Archive | `docs/archive/cdc-uart-audit.md`; measurements and original experiment scope retained |
| `docs/ci.md` | Update | `docs/ci.md` |
| `docs/fpga-clocking-history.md` | Archive | `docs/archive/fpga-clocking-history.md`; measurements and original experiment scope retained |
| `docs/fpga-clocking.md` | Merge | fpga.md (PLL/reset/constraints) |
| `docs/fpga-numerical-debug.md` | Archive | `docs/archive/fpga-numerical-debug.md`; measurements and original experiment scope retained |
| `docs/fpga-toolchain-validation.md` | Archive | `docs/archive/fpga-toolchain-validation.md`; measurements and original experiment scope retained |
| `docs/fpga-uart-echo-mini.md` | Remove | fpga.md (supported UART/clock/reset contract); the removed document is a retired procedure with simulation scope, not a physical inference result |
| `docs/fpga-uart-heartpacket-mini-pll.md` | Archive | `docs/archive/fpga-uart-heartpacket-mini-pll.md`; measurements and original experiment scope retained |
| `docs/fpga-uart-heartpacket-mini.md` | Archive | `docs/archive/fpga-uart-heartpacket-mini.md`; measurements and original experiment scope retained |
| `docs/fpga-uart-heartpacket.md` | Archive | `docs/archive/fpga-uart-heartpacket.md`; measurements and original experiment scope retained |
| `docs/fpga-verification-history.md` | Merge | fpga.md (physical validation) and archive/README.md (capture index) |
| `docs/fpga.md` | Update | `docs/fpga.md` |
| `docs/functional-robustness.md` | Archive | `docs/archive/functional-robustness.md`; measurements and original experiment scope retained |
| `docs/linear-fc1-optimization-2026-10-15.md` | Archive | `docs/archive/linear-fc1-optimization-2026-10-15.md`; measurements and original experiment scope retained |
| `docs/linear-mac-investigation-2026-10-15.md` | Archive | `docs/archive/linear-mac-investigation-2026-10-15.md`; measurements and original experiment scope retained |
| `docs/operator-chaining.md` | Archive | `docs/archive/operator-chaining.md`; measurements and original experiment scope retained |
| `docs/parallel-conv.md` | Archive | `docs/archive/parallel-conv.md`; measurements and original experiment scope retained |
| `docs/parallel-linear.md` | Archive | `docs/archive/parallel-linear.md`; measurements and original experiment scope retained |
| `docs/parallel-p8-timing.md` | Archive | `docs/archive/parallel-p8-timing.md`; measurements and original experiment scope retained |
| `docs/parallel-p8-validation.md` | Archive | `docs/archive/parallel-p8-validation.md`; measurements and original experiment scope retained |
| `docs/parallel-scalar-execution.md` | Archive | `docs/archive/parallel-scalar-execution.md`; measurements and original experiment scope retained |
| `docs/parallel-scaling-analysis.md` | Archive | `docs/archive/parallel-scaling-analysis.md`; measurements and original experiment scope retained |
| `docs/parallel-shared-control.md` | Archive | `docs/archive/parallel-shared-control.md`; measurements and original experiment scope retained |
| `docs/pooling-address-optimization-2026-10-15.md` | Archive | `docs/archive/pooling-address-optimization-2026-10-15.md`; measurements and original experiment scope retained |
| `docs/python-test-investigation.md` | Archive | `docs/archive/python-test-investigation.md`; measurements and original experiment scope retained |
| `docs/reference-provenance-migration.md` | Archive | `docs/archive/reference-provenance-migration.md`; measurements and original experiment scope retained |
| `docs/reference-provenance.md` | Archive | `docs/archive/reference-provenance.md`; measurements and original experiment scope retained |
| `docs/requantize-review.md` | Archive | `docs/archive/requantize-review.md`; measurements and original experiment scope retained |
| `docs/scala-test-investigation.md` | Archive | `docs/archive/scala-test-investigation.md`; measurements and original experiment scope retained |
| `docs/scalar-parameter-delivery.md` | Archive | `docs/archive/scalar-parameter-delivery.md`; measurements and original experiment scope retained |
| `docs/tensor-views.md` | Archive | `docs/archive/tensor-views.md`; measurements and original experiment scope retained |
| `docs/testing.md` | Update | `docs/testing.md` |
| `docs/timing-closure-2026-10-15.md` | Archive | `docs/archive/timing-closure-2026-10-15.md`; measurements and original experiment scope retained |
| `docs/training.md` | Update | `docs/training.md` |
| `docs/verification.md` | Merge | testing.md (references/validation) and architecture.md (numerical contract); numerical observations retained in archive/mnist-numerical-validation.md |

## Other documentation

| Original | Decision | Destination / rationale |
| --- | --- | --- |
| `README.md` | Update | Short onboarding, actual Make commands, evidence boundary and subject links |
| `AGENTS.md` | Update | Shared source boundaries, invariants, testing and Mini restrictions |
| `src/main/AGENTS.md` | Update | Generation ownership only; shared skills/rules remain at root |
| `src/test/AGENTS.md` | Update | Directory-specific test contracts and evidence limits |
| `vivado/AGENTS.md` | Update | Flow-specific constraints, stage selection and measurement requirements |
| `notes/REQUIREMENTS.md` | Merge | `docs/requirements.md`; single setup/version authority |
| `notes/TODO.md` | Archive | Original milestones/baselines in `docs/archive/development-roadmap-2026-10-17.md`; current tasks in `docs/development.md` |
| `notes/MODELS.md` | Merge | Model registry/task/shape/extension information in `docs/training.md`; source models remain authoritative |
| `notes/OPERATORS.md` | Merge | Operator support in `docs/architecture.md`, model composition in `docs/training.md` |
| `notes/PARAMETER_ADDRESSING.md` | Archive | `docs/archive/parameter-addressing.md`; baseline paths and numerical/timing results retained |
| `notes/REFERENCES.md`, `notes/RELATED_WORKS.md` | Keep | Thesis bibliography/research notes; not runtime/toolchain guidance |
| `notes/*.pdf` | Keep | Original project plans remain historical context, not current runtime instructions |
| `vivado/rtl/README.md` | Update | Explain the current Mini boundary and optional source directory without unsupported top overrides |
| Make help | Keep / check | Commands and defaults checked against root/subsystem Makefiles |
| Project skills | Keep; correct one source pointer | `debug-reference-mismatch` now points to existing MemoryHandler/BankedReadDispatcher sources; skill behavior unchanged |

## Preservation rules

No reference arrays, bitstream checksums, timing measurements or experiment
logs are deleted. Historical reports move to `archive/` with a scope notice.
The MNIST numerical observations and initial CI measurements are extracted into
separate archive records before their overlapping operational guides are merged.
The archive index distinguishes missing local artifacts and retired source paths
from current documentation links. Source files and toolchain behavior are outside
this change. See [documentation index](README.md) for the final active structure.

## Validation and counts

The final active structure is seven subject guides (requirements, training,
architecture, testing, FPGA, CI, development), a navigation index and this audit.
35 archive files include their index, moved reports/notes and extracted numerical,
CI and simulator observations. The two purely superseded guides removed without
archival are the stale architecture inventory and the retired echo procedure;
the table above identifies where their useful information survives.

| Scope | Before files / lines | After files / lines |
| --- | ---: | ---: |
| README | 1 / 225 | 1 / 97 |
| Root AGENTS | 1 / 57 | 1 / 69 |
| `docs/` top-level documents | 39 / 8,252 | 9 / 1,104 |
| `docs/` historical archive | 0 / 0 | 35 / 7,665 |
| `docs/` total, including archive | 39 / 8,252 | 44 / 8,769 |

Counts use every Markdown file present at inventory time, including four local
historical timing reports previously ignored at their old paths. Archive totals
also include the old roadmap/parameter-addressing notes moved from `notes/`, so
total docs count is not a count of new active guides. Lines are approximate
physical text lines; wrapping changes them. Root AGENTS decreases from 512 to
499 words while adding requested safeguards. Root plus nested agent instructions
decrease from 1,361 to 884 words; the nested files now contain scope-specific
rules rather than repeating the root skill table.

Validation performed during this documentation-only change:

- All 338 local Markdown/source links and heading anchors checked across README,
  agent guidance, active/archive docs, remaining notes and project skills: no
  unresolved targets. Missing historical outputs/retired source paths are plain
  identifiers with archive scope, not live links. External websites were not
  fetched or revalidated.
- 25 help/dry-run checks passed: root/subsystem Make help; reference preparation,
  extraction, saved-model checks, Mini build/program/clock simulation and the
  three physical verification commands; UART/orchestrator/reference/training
  CLI help. Dry runs selected Mini 50→100 MHz and safe SRAM programming, with
  preparation-only reference generation avoiding training. No training, reference
  regeneration, sbt/Vivado build, serial transaction or FPGA programming ran.
- All 21 explicitly named active-guide Scala suites found in current test source.
  Artifact/report paths were checked against implementation. Generated paths and
  optional `vivado/local.mk` are identified as runtime/configuration outputs.
- All 34 SHA256 identifiers found in tracked moved/merged historical documents
  remain present. Numerical experiment reports and arrays retain their original
  scope; raw artifact/reference data was not modified.
- Searches found no current instructions invoking retired board/diagnostic targets
  or scripts. Their names remain only in the archive or this disposition table.
  All modified/new files are Markdown; `git diff --check` passed. Make help needed
  no functional or textual correction.

## Remaining issues and evidence limits

- The consolidated physical automation still needs its first fresh Vivado build
  and complete physical smoke run. Prior physical Mini results are recorded
  separately in [FPGA operation](fpga.md#physical-validation-status).
- The CI Python setup omits pyserial despite UART test imports. This is a code/
  dependency follow-up, not fixed by a documentation patch; requirements gives
  an explicit local workaround and development tracks the task.
- Ignored raw evidence may be absent in a clean checkout, and no external
  retrieval/archive service is configured. Document links do not replace those
  datasets. External bibliography/vendor URLs were retained without live audit.
