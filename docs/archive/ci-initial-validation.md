# Initial CI validation record

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical local run; not the current suite inventory or a hosted CI result.

## Initial local validation record

Validation used isolated source-only copies with no pre-existing model artifacts, test resources, vectors or build output. Python: 43/43 passed. Scala unit/integration: 145/145 across all 29 suites passed. Generated-model selections: 13/13 chain/integer, 13/13 chain/ONNX and 3/3 Softmax/integer passed. Both complete chain runs measured 297 cycles for the first vector and 296 for the second; Softmax measured 435/434. These include setup/input/compute/output at the tensor interface, excluding compilation and UART.

All numerical preflight checks passed. The same fixture archive command used by CI was executed, restored into another empty directory and checked against all artifact/parameter/reference hashes. Actionlint 1.7.7 accepted tests.yml; Python tests also checked triggers, job structure, suite inventory drift, missing/empty/skipped/failed reports, fixture repeatability, compatibility entry points and rejection of changes at every known-Softmax output position. `git diff --check` passed.

The local machine uses Java 17, Verilator 5.044 and the pinned numerical libraries, but macOS/Python 3.13 rather than the hosted Ubuntu/Python 3.12 environment. The hosted workflow and a cold-cache Linux Verilator build have not been executed locally; their first GitHub run remains the platform validation. Primary Python numerical dependencies are pinned; transitive dependencies and runner-provided compiler patch versions are logged rather than fully locked.

