# FPGA workflow

The EmbedFire Shengteng Mini is the sole physical target: Artix-7
`xc7a200tfbv484-2`, 50 MHz on W19, PLL-generated 100 MHz, active-low reset on
Y19, UART RX W17 and TX V17, 115200 baud by default. Run Make from the repository
root with the Python environment containing `pyserial` and the project's reference
generation dependencies. No dependency installation occurs implicitly.

For labeled MNIST images, use the [PNG-to-INT8 UART workflow](mnist-uart.md).
It generates correctly quantized input and separate ONNX/integer expected outputs
without replacing permanent reference fixtures.

```bash
# Verify the currently programmed FPGA; never programs or resets it.
make verify-uart MODEL=mnist

# Prepare missing artifacts/references, build, check, program SRAM and verify.
make fpga-verify MODEL=mnist PARALLELISM=4

# Explicitly requested unattended SRAM programming campaign.
make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4"
```

`MODEL=gan` resolves to `gan_generator_int8`; other base names resolve to
`<MODEL>_int8`. Explicit quantized names also work. Single-configuration commands
honor `QUANT_MODEL` overrides. Sweeps resolve each model independently and require
explicit model lists or use `config.mk`'s configured `MODELS`; these defaults do
not imply every model has artifacts or will fit or meet timing. Supported campaign
parallelisms are 1, 2, 4; other values are reported as unsupported.

The three commands share `scripts/fpga_verify.py`. It uses the strict existing
reference validator and `scripts/fpga_uart.py` transaction implementation. Tensor
sizes come from model metadata. Input/output files are paired by their vector
identifier, and every manifest `test_indices` pair is verified without a count
argument or limit. The current schema requires consecutive indices; gaps, aliases,
stale files, incomplete node cohorts and hash mismatches fail validation. There
is no legacy opt-in or tolerance. Invalid cohorts are recorded as failures and
never transmitted or overwritten.

`verify-uart` is read-only with respect to models and references: it never trains,
extracts or generates data, and fails clearly if no trusted vectors exist.
`fpga-verify` and `fpga-sweep` prepare each model before any FPGA build. They reuse
an existing quantized ONNX export; only a missing ONNX triggers the existing
`train` target. Missing model JSON or parameters trigger `extract` on that ONNX.
Malformed or incompatible existing artifacts fail explicitly. If references
already exist, missing matching model artifacts fail without training/extracting
over their identity; restore the matching artifacts first.

An absent or completely empty reference directory triggers `reference-only`,
with `TEST_VECTORS=10` and `REFERENCE_SEED=0` by default for physical workflows.
For example, change the generation count/seed without limiting verification:

```bash
make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4" \
  TEST_VECTORS=20 REFERENCE_SEED=42
```

Five existing valid vectors mean five tests; twenty mean twenty tests, regardless
of `TEST_VECTORS`. A partial dataset, missing/invalid manifest, in-progress marker,
stale files or incompatible provenance fails preparation without regenerating
references. Preserve trusted or failing data before deliberate regeneration with
`make reference-only`. Training has no seed option; reference generation uses
the selected deterministic seed and records it in the manifest.

Each model's dataset is prepared, discovered and strictly validated once per
campaign. Sweeps freeze its identities, bytes and hashes for P=1/2/4 without
repeating preparation. Hash and file-set guards before each configuration,
programming operation and transmission reject changes. Preparation failures skip
that model's FPGA work and the sweep continues with the next model. Consolidated
JSON/Markdown/CSV reports include reused/generated/failed preparation outcomes,
actual vector counts, artifact and manifest hashes, and error reasons; preparation
logs and `MODEL/preparation/result.json` remain alongside configuration results.

## Physical validation status

The user demonstrated Mini UART communication at the native 50 MHz clock and
PLL-generated 100 MHz operation, followed by integer-exact `simple_mnist_int8`
P=1 and `mnist_int8` P=1/P=4 inference. Those results predate the consolidated
verification runner. The retained host captures include four matches and one
earlier mismatch; the failed experiment remains evidence, not a passing result.
[The archive index](archive/README.md#physical-capture-index) identifies their
paths, model identities and limitations.

**The persistent project flow passed a fresh MNIST P=4 Vivado 2026.1 build and
independent batch reopening on 2026-10-18, including synthesized/routed designs,
clock/constraint checks and regenerated timing/utilization reports. GUI visual
testing and a physical end-to-end run of the refactored campaign remain pending.**
[The cleanup validation record](archive/fpga-toolchain-validation.md) records
116 Python tests, 14 production UART/bridge Scala tests, Mini P=4 RTL elaboration
and a stubbed Tcl receipt check; none is a new physical inference run.
Historical captures do not identify P or bitstream hash by UART alone, and some
older local evidence paths are absent from this checkout. Do not attribute
historical results to the final automation.

## Serial transactions and recovery

Autodetection selects exactly one CH340 USB adapter with VID:PID `1A86:7523`.
Zero or multiple matches fail clearly; Digilent serial interfaces are excluded.
Override selection and bounded response timeout when necessary:

```bash
make verify-uart MODEL=mnist UART_PORT=/dev/cu.usbserial-140 UART_TIMEOUT=30
make fpga-verify MODEL=mnist UART_BAUD=115200 FPGA_STAGE_TIMEOUT=7200
```

`UART_BAUD` defaults to `FPGA_BAUD_RATE=115200`; full workflows use that same baud
for elaboration and the host. An already programmed image must use the selected
baud and model. The unframed protocol cannot identify the running model, board
parallelism or bitstream. Standalone reports therefore record the model/P as
requested and programming identity as `EXTERNAL_UNKNOWN`, with no asserted
bitstream hash. They establish sampled UART numerical agreement only.

Every transaction sends exactly one model input tensor, checks for stale and
premature bytes, receives exactly the output element count and checks for trailing
bytes. Every output is compared as signed INT8 with exact equality. Numerical
mismatches record every differing element and allow the next transaction on the
same open port. Timeouts, partial responses and protocol/serial faults preserve
raw TX/RX plus host timestamps and invalidate synchronization.

Standalone verification then skips remaining vectors without resetting or
programming. Full verification may close the UART and reload the same validated
SRAM image before the next vector. `FPGA_RECOVERIES=1` limits reload attempts per
configuration; `0` disables recovery. The failed vector remains failed, even if
recovery succeeds. Unavailable/failed recovery skips the remaining vectors and
allows the next configuration. No failed build/programming stage can reach UART.

## Build identity, ordering and programming

The default elaboration is always `ShengtengMiniTop → FPGATop → ModelTop`.
`FPGATop` remains an internal module. Other board profiles, physical tops, parts
and clock architectures are rejected. No top, PLL, XDC or UART
selection is needed for a normal command. `vivado/config.mk` loads optional
`vivado/local.mk`; remove obsolete profile settings there.

`fpga-build` includes `compile-model` exactly once. `compile-model` writes an
RTL identity containing model/parameter hashes, parallelism, precision, baud and
RTL hashes. Tcl selects Mini constraints, generates the existing PLL, verifies
clock domains and applies **production** `vivado/clocking/async_io.tcl` after
synthesis. That script retains UART synchronizer properties, first-stage RX
exceptions, reset assertion exceptions, jitter and TX asynchronous treatment.
`ShengtengMiniTop` feeds `!RESET || !locked` to `FPGATop`, which owns
asynchronous assertion and two-edge synchronous release. All model/UART logic
uses that generated domain. Clocking Wizard's `PRIM_SOURCE=No_buffer` leaves
input IBUF inference to the top; XDC owns the primary 20 ns clock and vendor IP
supplies generated clocks. The clock-IP signature includes tool version, part,
settings and Tcl source; `clock-output-hz.txt` rejects stale UART frequency
metadata. No fabric clock multiplier or behavioral synthesis fallback exists.

Each full configuration builds in its own report directory with fresh RTL,
bitstream and a unique verification token. A success receipt records the configured
RTL `top=ShengtengMiniTop`, part, model, P, clocks, constraints and token. Vivado's
internal design-object name (such as `design_1`) is recorded separately as
`design_name`. Synthesis independently checks the sources-fileset top and the
presence of the synthesized `FPGATop` and `ModelTop` hierarchy before accepting
the build. The hierarchy queries use Vivado's
[REF_NAME/ORIG_REF_NAME properties](https://docs.amd.com/r/2024.1-English/ug912-vivado-properties/REF_NAME).
Before programming,
the runner checks the receipt and RTL/model identities, routed setup/hold/pulse
width acceptance, internal constraint coverage and fully routed status. Standard
bitstream DRCs remain enabled. It saves routed-report hashes and bitstream SHA256,
then calls `fpga-program FPGA_REUSE_BUILD=1` to select `fpga-program-only` without
a redundant build. The SHA256 is checked again before each recovery load.

The workflow uses SRAM programming only: Digilent JTAG through openFPGALoader
(`-c digilent`) on macOS, Vivado `program_hw_devices` on Linux/Windows. No flash
commands are issued. Programming success is a tool result, not bitstream readback.
The runner forces the safe loader cable arguments in full campaigns.

Commands execute sequentially even under `make -j`. A directory lock at
`build/fpga-verification.lock` excludes concurrent verification processes. Do not
run independent lower-level builds/programming against an active campaign.
After a hard kill, confirm the old process is stopped before manually removing a
stale lock. SIGINT/SIGTERM checkpoint partial results and stop the active process
group; power loss/SIGKILL leave the latest checkpoint.

## Reports

Each invocation creates a unique `build/fpga-verification/<UTC timestamp>-<id>/`.
`FPGA_REPORT_DIR=build/my-new-run` selects a new directory inside the repository
(the Docker build mounts this repository). Existing destinations are refused.
Configurations live under `<model>/p<P>/`, with stage logs, generated RTL, Vivado
reports/bitstream, programming records, `result.json`, and per-vector raw traces.
Vivado output is captured in logs; compact progress appears on the terminal.

- `summary.md`: human-readable configuration table and links to details.
- `summary.json`: canonical atomic checkpoint, identities, stages and vector results.
- `results.csv`: one configuration per row for evaluation.
- `vectors.csv`: one vector per row, expected/received signed outputs and mismatch details.

PASS requires every required stage and every discovered vector to pass, with at
least one vector. Unsupported configurations, skipped vectors and failures make
the final exit status nonzero. Configuration failures never stop a sweep. Reports
separate build/timing/programming failures from numerical and protocol failures.

Timing fields describe host observations. `host_tx_drain_seconds` includes the
incomplete-input guard and host flush, `host_end_to_end_seconds` includes serial
opening/guards, and `nominal_uart_transfer_seconds` is observed byte count × 10 /
baud. None is pure inference latency. Actual model execution cycles are `null`;
the production protocol does not expose them.

## Persistent project and inspection

```bash
make fpga-project MODEL=mnist PARALLELISM=4
make fpga-project-check MODEL=mnist PARALLELISM=4
make -j4 fpga-build fpga-project-check MODEL=mnist PARALLELISM=4
# On a supported native graphical runtime:
make -j4 fpga-build fpga-gui MODEL=mnist PARALLELISM=4
```

All board commands select the same project:
`vivado/build/<quantized-model>/p<P>/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_<quantized-model>.xpr`.
The RTL lives in `generated/fpga/<quantized-model>/p<P>/`. Model/P directories
isolate projects even though the project basename is shared across parallelisms.
With `DUALPORT=true`, both default paths use `p<P>-dual/` instead of `p<P>/`,
keeping scalar and true dual-port configurations separate.
`FPGA_BUILD_ROOT` and `FPGA_RTL_DIR` can select other persistent directories inside
the repository; build roots must be below `vivado/build/` or `build/`.

`vivado/config.mk` supplies the board, tool version, clocks, constraints and paths.
`project.tcl` registers RTL, BlackBoxes, headers, model parameters, referenced
initialization partitions, simulation bench, XDC and Clocking Wizard IP. It
creates real project runs, `synth_1` and `impl_1`. `build.tcl` launches/waits for
those runs and exports the accepted bitstream as `board/nn_<quantized-model>.bit`.
The GUI's **Open Synthesized Design** and **Open Implemented Design** therefore
open the exact runs used to create the bitstream. Run reports and the exported
`board/reports/` include hierarchy, utilization, timing, clocks, exceptions,
CDC and methodology. There is no second implementation for inspection.

The unchanged production `clocking/async_io.tcl` is sourced by an
implementation-only, late unmanaged Tcl constraint loader, so it applies after
synthesis in both `open_run` and implementation. It retains full Tcl semantics;
the restricted XDC parser cannot execute its hierarchy checks and list operations.
This follows Vivado's [Tcl constraint-set workflow](https://docs.amd.com/r/en-US/ug903-vivado-using-constraints/Entering-XDC-Constraints).
Run hooks retain initialization layout/checkpoints/reports
and gate routed timing; opened designs verify the hierarchy/PLL/domains.
Initialization files keep their original RTL names; the synthesis pre-hook copies
their repository-relative layout into the persistent run directory. The project
references the original, hashed files. Keep the repository, generated RTL,
parameter partitions, project and IP products together; the `.xpr` is not a
standalone archive. Generated hooks and IP must be opened through the same
runtime/layout that created them. Docker always mounts this checkout at
`/workspace`; macOS host paths must not be used inside Vivado. Absolute paths
inside the checkout are translated by the wrapper, and project input paths are
stored relative to the repository. Moving to a native installation requires
cleaning that selected generated tree with `fpga-clean`, then using `fpga-project`
to recreate paths/IP for that runtime before rebuilding.

The earlier GUI target searched both OOC and board directories without ordering,
and the direct synthesis/place/route commands never populated the project's
runs. The new GUI target uses the exact board `.xpr` and explicit Make dependencies.
Combined goals (including reversed goal order and `-j`) wait for the build and
perform it once. `fpga-gui` alone prepares/reuses a project without launching
implementation; `fpga-gui-only` requires an existing project and never builds.
Both open completed `impl_1` when an accepted build exists.

`fpga-project-check` requires an existing `.xpr`. It invokes Vivado 2026.1
`open_project`, checks the part/top, model/P/content identity, registered and
readable sources, initialization files, constraints, compile order and PLL
configuration. For a completed build it verifies receipt/output hashes, checks
run freshness and uses `open_run` for both synthesis and implementation. It
verifies physical clocks/hierarchy and regenerates `check_synth_*` and
`check_route_*` reports, including routed timing and utilization. A project-only
check reports unstarted runs without asserting implementation or timing success.

## Lower-level commands and incremental builds

| Root target | Action | Direct `make -f vivado/Makefile` target |
| --- | --- | --- |
| `compile-model` | Reuse matching RTL or elaborate from existing artifacts | — |
| `fpga-project` | Prepare/reuse the persistent board project | `project` |
| `fpga-synth` | Complete/reuse its board synthesis run | `synth` |
| `fpga-build` | Complete/reuse synthesis, implementation and bitstream | `build` |
| `fpga-project-check` | Reopen and check an existing project/results | `check` |
| `fpga-gui` / `fpga-gui-only` | Prepare then open / open existing project | `gui` |
| `fpga-program` | Build, then program SRAM | `program` |
| `fpga-program-only` | Program existing bitstream without rebuilding | `program` |
| `fpga-clock-sim` | Separate vendor PLL/reset simulation project | `clock-sim` |
| `fpga-reports` / `fpga-clean` | List reports / delete selected generated tree | `reports` / `clean` |

RTL reuse compares model/parameter identities, elaboration settings, production
Scala/resource/build sources, emitted RTL and referenced initialization hashes.
Project reuse compares configuration and content hashes of all relevant inputs,
including RTL, parameters, constraints and Tcl. Changed inputs invalidate the
accepted receipt/bitstream and reset project results; unchanged completed runs
are reopened without rerunning synthesis or implementation. Clock IP has its own
version/part/settings/source signature and reuses matching products. Direct
Vivado Make requires already generated RTL with matching identity.

`FPGA_THREADS=6`, `FPGA_PHYS_OPT=1` and `FPGA_FAIL_TIMING=1` retain the implementation
settings. Each invocation retains a separate `board/logs/<flow>-<time>-<pid>.log`;
run logs remain under the project's `.runs/` directory. Failed preparation/builds
invalidate acceptance, preserve diagnostic logs and return nonzero through Make.
`fpga-clean` removes only the selected, marked generated Vivado build tree,
including its logs/IP/results. It refuses unmarked or unsafe paths and preserves
other model/P trees, generated RTL/parameters, models, references and campaigns
outside that selected tree. Root `make clean` is the complete reset: it removes
all generated models, references, shared RTL/parameter partitions, Scala/simulator
outputs, all Vivado build trees (including legacy OOC outputs), and every campaign
under `build/`. Tracked fixtures and README files are preserved. `clean-all` also
removes datasets. Normal builds retain their existing reuse checks. Run cleanup
separately from builds and ensure no other build/campaign is active. See
[cleanup ownership](development.md#cleanup-ownership) for the full audit and
custom-path limits.

## Platform tools

Linux/WSL uses native `FPGA_VIVADO_LINUX=vivado`. Windows uses GNU Make/Bash with
`FPGA_VIVADO_WINDOWS=C:/Xilinx/2026.1/Vivado/bin/vivado.bat`. macOS uses
`vivado/docker/vivado-docker`, the existing 2026.1 runtime/install/user volumes and
`FPGA_LICENSE_FILE`. Defaults are image `vivado-runtime:2026.1-rosetta`, volumes
`vivado-2026.1` / `vivado-2026.1-user`, settings
`/opt/Xilinx/2026.1/Vivado/settings64.sh` and license
`~/.licenses/xilinx/Xilinx.lic`; override the corresponding `FPGA_DOCKER_*`
variables or `FPGA_LICENSE_FILE`. `FPGA_RUNTIME=docker|native` makes runtime
selection explicit. The wrapper checks Docker service, image, volumes, license
and settings before starting Vivado; it never installs or starts services.

GUI launching is unavailable in the current macOS/Colima runtime. `fpga-gui`
prints the exact host `.xpr` path and a headless check command, then fails clearly
without attempting X11. Use `make fpga-build fpga-project-check MODEL=mnist
PARALLELISM=4` there. Native Linux/Windows GUI launch uses the same checked project;
it requires an installed graphical Vivado runtime. GUI visual behavior is not
established by batch validation alone.

See [requirements](requirements.md). Hardware-manager
selectors are `FPGA_HW_SERVER`, `FPGA_HW_TARGET`, `FPGA_HW_DEVICE`; select exactly
one device. The normal macOS programmer is `FPGA_OPENFPGALOADER`.

## Smoke test and limits

First run the mocked infrastructure tests without accessing hardware:

```bash
python3 -B -m unittest discover -s tests -p 'test_fpga*.py' -v
python3 -B -m unittest discover -s tests -p test_makefile.py -v
python3 -B -m unittest discover -s tests -p test_vivado_integration.py -v
```

For the already programmed, known `mnist_int8` P=4 Mini, the small physical smoke
check is `make verify-uart MODEL=mnist PARALLELISM=4`. Inspect `summary.md`, confirm
zero protocol errors and exact output. This leaves FPGA configuration untouched.
The subsequent single-configuration build/program smoke command is
`make fpga-verify MODEL=mnist PARALLELISM=4 FPGA_RECOVERIES=0`. Inspect the build
identity, routed timing, programming record and every vector before requesting a
multi-model sweep. The implementation validation does not start such a campaign.

No automatic available-model discovery is provided. Only integer reference
cohorts are used. Current graphs must satisfy the existing single-chain executor;
unsupported operators/graphs encountered by elaboration are build failures with
logs. Capacity/timing and model numerical behavior require actual builds and
physical tests. Vivado acceptance checks use the saved 2026.1 report format and
fail closed on missing/changed report text. CDC/methodology reports are retained
for review: the existing asynchronous UART pin can report CDC-1 despite its
explicit first-stage exception; the automated gate is not a general CDC signoff
or an electrical metastability measurement.

Historical measurements and raw-evidence locations are separated in the
[evidence archive](archive/README.md). Retired bring-up procedures are not
supported operating instructions.
