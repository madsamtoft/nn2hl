# FPGA workflow

The sole board is EmbedFire Shengteng Mini (Artix-7). Run Make from repo root
with Python `pyserial` and reference-generation dependencies; installation is
explicit. Use the [platform settings](#platform-tools) for runtime/serial issues,
[report locations](#reports) for failures, or [build identity](#build-identity-ordering-and-programming)
for clock/constraint problems.

| Board contract | Value |
| --- | --- |
| Part | `xc7a200tfbv484-2` |
| Clock | W19, 50 MHz input → PLL-generated 100 MHz |
| Reset | Y19, active low |
| UART | RX W17, TX V17, default 1000000 baud |

## Verification commands and preparation

```bash
# Existing FPGA image; no programming/reset or artifact/reference generation.
make verify-uart MODEL=mnist

# Program an existing accepted build, then test all existing trusted vectors.
# No training, extraction, reference generation, elaboration or FPGA build.
make fpga-verify-existing MODEL=mnist PARALLELISM=4 DUALPORT=1 PIPELINING=0

# Prepare missing data, build/check, program SRAM, verify one configuration.
make fpga-verify MODEL=mnist PARALLELISM=4

# Only for an explicitly requested unattended SRAM campaign.
make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4"
```

All use `scripts/fpga_verify.py`, the strict reference validator and
`scripts/fpga_uart.py`. `MODEL=gan` resolves to `gan_generator_int8`; other base
names resolve to `<MODEL>_int8`; explicit quantized names also work. Single runs
honor `QUANT_MODEL`; sweeps resolve models independently from explicit lists or
`config.mk`'s `MODELS`. Configured names do not promise artifacts/capacity/timing.
Campaign P values are 1/2/4; others are reported unsupported. There is no automatic
available-model discovery, legacy opt-in or numerical tolerance.

For labeled images, [MNIST UART inputs](mnist-uart.md#fpga-input-modes) provides
paired raw UInt8/quantized INT8 inputs and separate ONNX/integer expectations
without replacing permanent fixtures.

### Artifact and reference preparation

`fpga-verify-existing` uses `fpga-program-only` under the programming/UART lock.
It validates saved RTL/model identities, dual-port/pipelining selection, build
receipt, bitstream/checkpoint hashes and routed acceptance before programming.
It fails on missing or incompatible evidence without preparing data or rebuilding.
Default paths are the same as `fpga-program-only`; override `FPGA_BUILD_ROOT` and
`FPGA_RTL_DIR` together for a build saved elsewhere in the repository. Reports
mark the build `REUSED` and retain its original verification token separately.
Recovery reloads the same validated bitstream using `fpga-program-only`.

For an explicitly requested sequential SRAM campaign using existing builds:

```bash
# Defaults cover both DUALPORT and PIPELINING settings. DUALPORT=1 skips P=1.
./fpga_test_sweep.sh UART_PORT=/dev/ttyUSB0

# Select just the builds to test; both base and quantized model names work.
MODELS="mnist small_resnet" PARALLELISMS="2 4" DUALPORTS=1 PIPELININGS="0 1" \
  ./fpga_test_sweep.sh UART_PORT=/dev/ttyUSB0 FPGA_RECOVERIES=0
```

The wrapper continues after failures and returns nonzero if any configuration
fails. `LOG_DIR` selects a new repository-local directory; otherwise reports go
under `build/fpga_test_sweep_<timestamp>_<id>/`. Its `summary.md` links each
configuration's standard Markdown/JSON/CSV reports and UART traces; `summary.tsv`
and `summary.log` record configuration outcomes, exit codes and durations.
No pipelining fallback is attempted. Higher P values require their own accepted
saved build; allowing verification does not establish general physical support.

`verify-uart` and `fpga-verify-existing` require existing trusted vectors and never
prepare data. Full
workflows prepare each model before any build:

| Existing state | Action |
| --- | --- |
| Matching ONNX/JSON/parameters exist | Reuse them |
| ONNX exists, references absent, JSON/parameters missing | Run `extract` |
| ONNX missing, no existing references | Run `train` |
| References exist but matching artifacts are missing | Fail; restore matching artifacts without training/extracting over their identity |
| Malformed/incompatible artifacts | Fail explicitly |
| Reference directory absent/completely empty | Run `reference-only`, default `TEST_VECTORS=10 REFERENCE_SEED=0` |
| Partial, stale, interrupted or invalid reference cohort | Fail without overwriting/regenerating it |

Only integer cohorts are used. [Strict preflight](testing.md#provenance-preflight-and-legacy-compatibility)
checks the complete model/node cohort and pairs by manifest vector ID; every
`test_indices` pair is transmitted, with no count limit. `TEST_VECTORS` controls
new generation only: five existing vectors mean five tests even if it is 20.
For new data, overrides such as
`make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4" TEST_VECTORS=20 REFERENCE_SEED=42`
change generation, not verification count. Preserve trusted/failing data before
deliberate `reference-only`; the seed controls reference inputs, not training
(which has no seed option).

Preparation/discovery/strict validation occurs once per model/campaign; sweeps
freeze identities, bytes and hashes across P=1/2/4. Hash/file-set guards before
each configuration, programming operation and transmission reject changes.
A preparation failure skips that model's FPGA work and continues the sweep.
Reports retain reused/generated/failed preparation, counts, hashes and reasons;
logs and `MODEL/preparation/result.json` accompany configuration results.

## Physical validation status

The 2026-11-21 [Small ResNet investigation](../build/small-resnet-parallel-20261121/REPORT.md)
records exact saved-model simulation and routed 100 MHz results, with P=2/P=4/P=8
accepted using the production Mini wrapper and unchanged constraints. Its table
distinguishes functional results, routed acceptance and higher-P resource/timing
limits. These results do not establish a new programmed-board inference run.

The [timing-first refactor](../build/timing-first-20261122/REPORT.md) qualifies the
current Small ResNet export at P16, dual-port, PIPELINING=1 using post-route
routing/pin/restructure optimization: setup +0.063 ns, hold +0.048 ns, pulse
+3.870 ns, zero timing violations and zero routing errors. Strict model checks
pass at 603,706 P16 inference clocks (6.03706 ms at the accepted 100 MHz).
The margin is below the preferred +0.5 ns, slice packing is near full, and no
programmed-board inference or physical support for other new configurations is
established by this checkpoint. Model/parameter identities differ from the
21 November physical baselines; consult the report before comparing resources.

Historical user captures demonstrated native 50 MHz and PLL 100 MHz UART operation,
then integer-exact `simple_mnist_int8` P=1 and `mnist_int8` P=1/P=4 inference.
They predate the consolidated runner. Retained captures include four matches and
one earlier mismatch; [the capture index](archive/README.md#physical-capture-index)
records identities/limits. UART alone identifies neither P nor bitstream hash,
and some older local paths are absent; these are not final-automation results.

The persistent-project flow passed a fresh MNIST P=4 Vivado 2026.1 build and
independent batch reopening on 2026-10-18, including synth/routed designs,
clock/constraint checks and regenerated reports. **GUI visual testing and physical
end-to-end execution of the refactored campaign remain unestablished here.**
The [cleanup validation record](archive/fpga-toolchain-validation.md) retains
116 Python tests, 14 production UART/bridge Scala tests, Mini P=4 elaboration and
a stubbed Tcl receipt check; none establishes a new physical inference run.

## Serial transactions and recovery

Autodetection requires exactly one CH340 VID:PID `1A86:7523`; zero/multiple matches
fail and Digilent serial interfaces are excluded. Override with
`UART_PORT=/dev/cu.usbserial-140 UART_TIMEOUT=30` on a verification command.
`UART_BAUD` defaults to `FPGA_BAUD_RATE=1000000`; full workflows use that baud for
host and elaboration. `FPGA_STAGE_TIMEOUT=7200` bounds full-workflow stages.
At 100 MHz the UART uses 100 clocks per bit. Use a USB-to-UART adapter and
driver that support 1 Mbaud. Port autodetection does not check speed support.
The Mini CH340 on Linux cannot deliver 5 Mbaud even when the tty reports it.
See the [driver measurements and alternatives for existing images](uart-5mbaud.md).
For slower adapters, set `FPGA_BAUD_RATE=115200` on both build and verification
commands, or choose another supported rate.

An existing image must match baud/model. The unframed protocol cannot identify
running model/P/bitstream: standalone reports label them requested and use
`EXTERNAL_UNKNOWN` programming identity without asserted bitstream hash. Their
claim is sampled numerical UART agreement.

Each transaction sends one metadata-sized input tensor, rejects stale/premature
bytes, receives exactly N output bytes plus eight cycle bytes, then rejects extra
bytes. Outputs compare as signed INT8 with exact equality. Numerical mismatches
record every differing element and permit another transaction on the open port.
Timeout/partial/protocol/serial faults preserve raw TX/RX and timestamps, then
invalidate synchronization.

Standalone verification skips remaining vectors after synchronization loss without
reset/programming. Full verification may close UART/reload the same validated
SRAM image before the next vector: `FPGA_RECOVERIES=1` permits one reload per
configuration, `0` disables it. The failed vector stays failed. Unavailable/failed
recovery skips remaining vectors and continues to the next configuration.
Failed build/programming stages never reach UART.

### UART response and execution cycles

Response layout is `[N model output bytes][8 cycle-count bytes]`, N from
`model.json`. Tensor order/INT8 values are unchanged. The trailing unsigned 64-bit
count is least-significant byte first, separate from ONNX outputs/references;
old firmware without metadata fails as incomplete. Tensor/metadata share one
timeout; missing/truncated metadata or bytes after N+8 fail. `events.jsonl`
separates `model_output`, `cycle_count`, `after_response`; raw captures remain.
`scripts/fpga_uart.py` prints tensor and cycles separately even on numerical mismatch.
Use `--output result.hex` to save the actual tensor after a complete response,
one two-digit HEX byte per line in UART order, excluding the cycle count.
The file must be new. A mismatch with `--expected` still saves the actual tensor
and exits with status 1. You can combine `--output` with `--trace`. Raw
`--diagnostic` captures do not decode a tensor and cannot use `--output`.

`ModelTop` counts in the model/UART execution domain (Mini: 100 MHz):

| Event | P=1 | Banked P=2/4 |
| --- | --- | --- |
| Start at zero | Final input packet accepted/stored | `fabric.completed` in `waitLoad`, after physical input-write commit/ownership availability |
| Stop/freeze | Final `handler.write.completed` accepted destination write | Final-stage `fabric.completed`, after queued writes, reads and lane pipelines drain |

Every rising edge after start through completion increments once: elapsed clock
periods between those edges. Internal stalls/bookkeeping count; a view-only model
starts/stops on one edge and reports zero. UART input/raw lookup/partial tensors,
host pauses before full-input commit, output reads/buffering/TX backpressure and
host output delays are excluded. Raw conversion precedes packing/full-input commit.
For seconds, divide by the actual execution clock, not an assumed Mini clock.

A dedicated UART shift register transmits the frozen count after tensor bytes;
the next request waits for the eighth metadata byte's full stop bit. Reset cancels
partial input, execution/output/metadata and clears measurement. Reset/re-synchronize
after interruption; protocol faults latch until reset. The counter saturates at
`2^64-1` (at least that many cycles), never wraps.

Instrumentation costs 133 source register bits (64 counter + 2 status + 64 UART
snapshot/shift + 3 byte index), saturating increment and byte selection/control,
with no inference pipeline stage. Eight extra 8N1 characters cost nominally
80/baud seconds (80 µs at 1000000), plus existing inter-character gaps.
These are RTL-level costs; physical resources/timing require a matching build.

## Build identity, ordering and programming

### Board clock, reset and constraints

Default hierarchy is `ShengtengMiniTop → FPGATop → ModelTop`; `FPGATop` is internal.
Other profiles/tops/parts/clock architectures are rejected. Normal commands need
no top/PLL/XDC/UART selection. `vivado/config.mk` loads optional `vivado/local.mk`;
remove obsolete profiles there.

`fpga-build` includes `compile-model` once. RTL identity binds model/parameters,
P, precision, baud, input mode/preprocessing/LUT and RTL hashes. Quantized input
is default; raw MNIST selects `FPGA_INPUT_MODE=raw-uint8`
`FPGA_INPUT_CONTRACT=mnist-totensor-f32-v1`; see [input commands](mnist-uart.md#fpga-input-modes).

Tcl selects Mini constraints/generates the existing PLL, verifies domains and
applies production `vivado/clocking/async_io.tcl` after synthesis. Preserve its
UART synchronizer properties, first-stage RX/reset-assertion exceptions, jitter
and asynchronous TX treatment. `ShengtengMiniTop` sends `!RESET || !locked` to
`FPGATop` for asynchronous assertion/two-edge synchronous release. All model/UART
logic uses the generated domain. Clocking Wizard `PRIM_SOURCE=No_buffer` leaves
input IBUF inference to the top; XDC supplies the primary 20 ns clock, IP its
generated clocks. IP signatures bind version/part/settings/Tcl;
`clock-output-hz.txt` rejects stale UART clock metadata. There is no fabric
multiplier or behavioral synthesis fallback.

### Acceptance receipts and SRAM programming

Full configurations use isolated report directories, fresh RTL/bitstream and a
unique token. Receipts record RTL `top=ShengtengMiniTop`, part, model/P, clocks,
constraints and token; Vivado object `design_name` (e.g. `design_1`) is separate.
Synthesis checks sources-fileset top and synthesized `FPGATop`/`ModelTop` hierarchy
using [REF_NAME/ORIG_REF_NAME](https://docs.amd.com/r/2024.1-English/ug912-vivado-properties/REF_NAME).

Before programming, the runner verifies receipt/RTL/model identities, routed
setup/hold/pulse-width acceptance, internal constraint coverage and full routing;
standard bitstream DRC remains enabled. It saves routed-report hashes/bitstream
SHA256 and calls `fpga-program FPGA_REUSE_BUILD=1` to select `fpga-program-only`
without rebuilding. SHA256 is rechecked before recovery loads.

Only SRAM is programmed: macOS uses openFPGALoader `-c digilent` with safe cable
arguments forced in campaigns; Linux/Windows uses Vivado `program_hw_devices`.
No flash commands run. Programming success is a tool result, not image readback.

Commands serialize even under `make -j`; `build/fpga-verification.lock` excludes
concurrent verification. Do not run independent low-level builds/programming
against a campaign. After hard kill, confirm termination before removing a stale
lock. SIGINT/SIGTERM checkpoint results/stop the process group; power loss/SIGKILL
leave the latest checkpoint.

## Reports

Each run creates `build/fpga-verification/<UTC timestamp>-<id>/`.
`FPGA_REPORT_DIR=build/my-new-run` selects a new repository-local directory;
existing destinations are refused. Docker mounts this repository. Configurations
use `<model>/p<P>/` with stage logs, RTL, Vivado reports/bitstream, programming
records, `result.json` and vector traces. Terminal progress is compact; detailed
Vivado output stays in logs.

| File | Contents |
| --- | --- |
| `summary.md` | Configuration table/links |
| `summary.json` | Atomic canonical checkpoint, identities/stages/vector results |
| `results.csv` | One configuration per row |
| `vectors.csv` | One vector per row, expected/received signed values, mismatches, model/P/index, `actual_model_execution_cycles` |

PASS requires every stage and discovered vector, at least one vector. Unsupported,
skipped or failed work makes exit nonzero; configuration failures continue the
sweep. Reports distinguish build/timing/programming, numerical and protocol failures.

`host_tx_drain_seconds` includes incomplete-input guard/flush;
`host_end_to_end_seconds` includes serial opening/guards;
`nominal_uart_transfer_seconds` is observed bytes × 10/baud. These are host
observations, distinct from hardware `actual_model_execution_cycles` in terminal,
JSON/vector CSV even on numerical mismatch. Incomplete transactions have no
invented count (`null` JSON/empty CSV); cycles do not determine numerical PASS.

### Reproducible comparisons

Reuse existing manifests/receipts; preserve reports, logs/checkpoints and a small
comparison before rerunning. Do not run extra stages merely to fill a table.

| Identity / result | Record |
| --- | --- |
| Source | Revision and working-tree diff or diff identity |
| Functional data | `reference.json` path/hash; reuse its model, ONNX/JSON/parameter hashes, source, seed, precision, ONNX Runtime policy/version; identify saved input vectors, especially unseeded runs |
| Elaboration | P, batch/shapes, top/arguments, clock/baud/verification flags; RTL, BlackBox and initialization identities; distinguish simulation RTL from saved FPGA RTL |
| Vendor run | Actual Vivado version/build, part/speed grade, effective constraint sources/order/scopes, directives and synthesis/implementation stage |
| Simulation/performance | Backend/version, vector count, exact result and measured cycles/latency/throughput; define setup/input/compute/output/stall/UART boundaries |
| Mapping/timing | LUT/FF/BRAM/DSP and messages/hierarchy, synthesis vs routed counts; WNS/TNS, hold slack/violations, critical endpoints/delay and applicable closure checks |

For every timing-optimization candidate, record final routed WNS/TNS, failing
endpoint counts by Vivado path group and distinct critical-path family, absolute
and baseline-relative LUT/FF/DSP/BRAM utilization, functional reference-test
results, and measured inference cycles relative to the baseline on identical
saved vectors. Record transaction cycles separately. Preserve rejected trials
and failures; unavailable measurements need a reason, not a substituted estimate
or an implied pass.

List intentional differences before attributing deltas to an optimization. Original
ONNX-vs-integer comparisons need first divergence/explained approximations;
operator/node/model simulation establishes hardware function/protocols. Missing
evidence stays unverified: projections/watchdog bounds are not measured cycles,
synthesis/improved WNS alone is not routed closure/faster execution. Reuse reference
metadata logic; substantial manifest automation is a separate task.

### Architectural pipeline verification and comparison

Use `PIPELINING=1` for the accepted v32 structural pipeline in final synthesis.
The default `PIPELINING=0` disables optional pipelining.
The earlier enabled implementation is no longer a separate selectable mode.
An old implementation requires its old source revision and cannot be presented
as a same-revision comparison. Use off/on below for a controlled comparison;
preserve existing historical enabled reports separately.

The [structural pipeline comparison](structural-memory-pipelining.md) records
the single-stage baseline and subsequent structural plans. To inspect saved
builds, `logs/vivado_summarize.py` reads each plan from the RTL identity
whose hash matches the build receipt. Use `--rtl-root` for a non-default
generated RTL tree or `--runs` for individual completed directories containing
`rtl/identity.json` and `vivado/board`. The CSV includes routed TNS, the
pipeline version, added read/write cycles, network shapes and read schedule.
Individual runs omit simulation sweep data because its keys omit the source
revision. The comparison report shows how to reproduce the summary.

Run from the repository root with the tools in [requirements](requirements.md).
These commands reuse saved artifacts/vectors and do not train, regenerate
references or program hardware.

```bash
# Fast planner smoke; the packet/control tests use the bundled Scala simulator.
sbt 'testOnly memory.MemoryPipeliningSpec -- -z "add write delivery"'
sbt -Dnn2hl.verify=true 'testOnly generator.StageWriteDeliverySpec'

# Targeted integrated checks: mirrored Add, buffered Conv, stage transitions/reset.
make_env='CXX=clang++ CFG_CXXFLAGS_PCH_I=-include-pch CFG_GCH_IF_CLANG=.gch'
env PATH="$HOME/.local/verilator-5.044/bin:$PATH" CC=clang CXX=clang++ \
  CXXFLAGS=-Wno-unused-command-line-argument MAKEFLAGS="$make_env" \
  sbt -Dsimulator=verilator -DverilatorJobs=2 -Dnn2hl.verify=true -Dnn2hl.pipelining=1 \
  'testOnly model.BankedResidualSpec -- -z "P16 dual-port"' \
  'testOnly model.ParallelConvSpec -- -z "architectural delivery"' \
  'testOnly model.ParallelExecutionSpec -- -z "registered stage control across stalls and repeated models at P=32 dual=true pool=false"' \
  'testOnly model.ParallelExecutionSpec -- -z "cancel registered stage control"'

# Small saved-model smoke on the existing integer cohort (one vector per setting).
make test-model MODEL=simple_mnist TEST_VECTORS=1 PARALLELISM=1 PIPELINING=0
make test-model MODEL=simple_mnist TEST_VECTORS=1 PARALLELISM=2 PIPELINING=0
make test-model MODEL=simple_mnist TEST_VECTORS=1 PARALLELISM=4 PIPELINING=0
make test-model MODEL=simple_mnist TEST_VECTORS=1 PARALLELISM=4 PIPELINING=1
NN2HL_MODEL_REPEATS=2 make test-model MODEL=simple_mnist TEST_VECTORS=1 \
  PARALLELISM=16 DUALPORT=1 PIPELINING=1

# Complete saved MNIST cohort at P32, plus every expanded node.
# ModelTopTest repeats the cohort twice without reset. Nodes use integer references.
mnist_vectors=$(.venv/bin/python -c 'import json; m=json.load(open("verification/vectors/mnist_int8/reference.json")); n=len(m["test_indices"]); assert m["test_indices"] == list(range(n)); print(n)')
NN2HL_MODEL_REPEATS=2 make test-model test-nodes MODEL=mnist \
  PARALLELISM=32 DUALPORT=1 PIPELINING=1 TEST_VECTORS="$mnist_vectors" \
  REFERENCE_SOURCE=integer REQUANTIZE_FRACTIONAL_BITS=32 SOFTMAX_FRACTIONAL_BITS=24
```

The following runs synthesis and implementation for P16/P32, off/on, in a fresh
comparison directory. Each variant has distinct RTL, checkpoints and reports.
Keep the checkout/diff, artifacts, vectors, tool version and effective constraints
fixed until all runs finish. A failed timing gate is retained as a failure; the
loop continues to collect the other variants and returns nonzero if any failed.

```bash
mkdir -p build
comparison=$(mktemp -d build/architectural-pipeline-XXXXXXXX)
git rev-parse HEAD > "$comparison/revision.txt"
git diff --binary HEAD > "$comparison/source.diff"
git ls-files --others --exclude-standard -z -- src/main/scala src/test/scala \
  | xargs -0 -r sha256sum > "$comparison/untracked-source.sha256"
failures=0
for p in 16 32; do
  for pipeline in 0 1; do
    make fpga-synth fpga-build MODEL=mnist PARALLELISM="$p" \
      DUALPORT=1 PIPELINING="$pipeline" \
      FPGA_PART=xc7a200tfbv484-2 FPGA_FAIL_TIMING=1 \
      REQUANTIZE_FRACTIONAL_BITS=32 SOFTMAX_FRACTIONAL_BITS=24 \
      FPGA_RTL_DIR="$comparison/p$p/pipeline$pipeline/rtl" \
      FPGA_BUILD_ROOT="$comparison/p$p/pipeline$pipeline/vivado" \
      || failures=$((failures + 1))
  done
done
(exit "$failures")

# Optional P64 structural/physical exploration; no assertion of device support.
make fpga-synth fpga-build MODEL=mnist PARALLELISM=64 DUALPORT=1 PIPELINING=1 \
  FPGA_PART=xc7a200tfbv484-2 FPGA_FAIL_TIMING=1 \
  REQUANTIZE_FRACTIONAL_BITS=32 SOFTMAX_FRACTIONAL_BITS=24 \
  FPGA_RTL_DIR="$comparison/p64/pipeline1/rtl" \
  FPGA_BUILD_ROOT="$comparison/p64/pipeline1/vivado"
```

Board defaults enforce the same 50→100 MHz PLL, Mini top and clock constraints.
The commands neither relax synchronous paths nor change arithmetic precision.
Inspect each variant's `vivado/board/reports/` and logs for actual routed setup
and hold results, fanout/path families, LUT/FF/DSP/BRAM and slice occupancy.
Simulation and structural register cuts do not establish routed 100 MHz closure.

## Persistent project and inspection

```bash
make fpga-project MODEL=mnist PARALLELISM=4
make fpga-project-check MODEL=mnist PARALLELISM=4
make -j4 fpga-build fpga-project-check MODEL=mnist PARALLELISM=4
# Native graphical runtime only:
make -j4 fpga-build fpga-gui MODEL=mnist PARALLELISM=4
```

### Project paths and runtime portability

All board commands select
`vivado/build/<quantized-model>/p<P>/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_<quantized-model>.xpr`;
RTL is in `generated/fpga/<quantized-model>/p<P>/`. Model/P isolate projects despite
shared basenames. `DUALPORT=1` uses `p<P>-dual/` in both paths.
`FPGA_BUILD_ROOT`/`FPGA_RTL_DIR` allow other repository-local destinations;
build roots must lie below `vivado/build/` or `build/`.

`vivado/config.mk` supplies tools/clocks/constraints/paths. `project.tcl` registers
RTL/BlackBoxes/headers, parameters/initialization partitions, bench, XDC and Clocking
Wizard IP. `build.tcl` launches/waits for real `synth_1`/`impl_1` runs and exports
`board/nn_<quantized-model>.bit`. GUI **Open Synthesized/Implemented Design** uses
those same runs. Run and `board/reports/` outputs include hierarchy, utilization,
timing, clocks, exceptions, CDC and methodology; there is no separate inspection build.

Production `clocking/async_io.tcl` is an implementation-only late unmanaged Tcl
constraint loader, active in implementation/`open_run`. Full Tcl is needed for
hierarchy/list operations that restricted XDC parsing cannot execute; see AMD's
[Tcl constraint-set workflow](https://docs.amd.com/r/en-US/ug903-vivado-using-constraints/Entering-XDC-Constraints).
Hooks retain initialization/checkpoints/reports, gate routed timing and check
opened hierarchy/PLL/domains. The synth pre-hook copies initialization into the run
directory with original RTL-relative names; the project references hashed originals.

Keep repository, RTL, parameter partitions, project and IP together: `.xpr` is not
a standalone archive. Reopen through the creating runtime/layout. Docker mounts
`/workspace`; never pass macOS host paths inside Vivado. The wrapper translates
absolute checkout paths; project inputs are repository-relative. Moving to native
Vivado needs selected-tree `fpga-clean`, `fpga-project`, then rebuild for new paths/IP.

### GUI and project checks

Combined goals, including reversed order/`-j`, wait for one build.
`fpga-gui` prepares/reuses a project without launching implementation;
`fpga-gui-only` requires an existing project and never builds. Both open completed
`impl_1` when an accepted build exists.

`fpga-project-check` requires `.xpr` and uses Vivado 2026.1 `open_project` to check
part/top, model/P/content identity, readable registered sources/initialization,
constraints, compile order and PLL. Completed builds additionally require receipt/
output hashes and fresh runs; it opens synth/implementation designs, verifies
physical clocks/hierarchy and regenerates `check_synth_*`/`check_route_*` reports,
including routed timing/utilization. A project-only check reports unstarted runs
without claiming timing/implementation success.

## Lower-level commands and incremental builds

| Root target | Action | Direct `make -f vivado/Makefile` target |
| --- | --- | --- |
| `compile-model` | Reuse matching RTL or elaborate saved artifacts | — |
| `fpga-project` | Prepare/reuse board project | `project` |
| `fpga-synth` | Complete/reuse board synthesis | `synth` |
| `fpga-build` | Complete/reuse synthesis, route, bitstream | `build` |
| `fpga-project-check` | Reopen/check existing project/results | `check` |
| `fpga-gui` / `fpga-gui-only` | Prepare/open vs open existing project | `gui` |
| `fpga-program` / `fpga-program-only` | Build/program vs program existing bitstream | `program` |
| `fpga-clock-sim` | Separate vendor PLL/reset simulation | `clock-sim` |
| `fpga-reports` / `fpga-clean` | List reports / remove selected generated tree | `reports` / `clean` |

Direct Vivado Make requires generated RTL with matching identity. RTL reuse checks
model/parameters, elaboration settings, Scala/resource/build sources, emitted RTL
and initialization hashes. Project reuse checks configuration/content of RTL,
parameters, constraints and Tcl. Changed inputs invalidate receipt/bitstream and
reset results; matching completed runs reopen without synthesis/implementation.
Clock IP reuses its own version/part/settings/source signature.

### Worker threads and VM memory diagnosis

`FPGA_THREADS=6`, `FPGA_PHYS_OPT=1`, `FPGA_FAIL_TIMING=1` are defaults.
`FPGA_POST_ROUTE_PHYS_OPT=0` is the default. Setting it to `1` runs
`phys_opt_design -routing_opt -critical_pin_opt -restruct_opt` in the route-post
hook before the final reports and unchanged timing gate. It does not request
clock optimization. This setting is included in project identity; changing it
invalidates project reuse, so use a separate generated build root to retain
failure evidence. The selected timing-first candidate requires it:

```bash
make fpga-build MODEL=small_resnet PARALLELISM=16 DUALPORT=1 PIPELINING=1 \
  FPGA_POST_ROUTE_PHYS_OPT=1 FPGA_THREADS=2 \
  FPGA_RTL_DIR=build/timing-first-production/rtl \
  FPGA_BUILD_ROOT=build/timing-first-production/fpga
```

Qualification continued the preserved routed checkpoint through this production
hook and bitstream generation. This exact fresh end-to-end command has not been
rerun after adding the option; the original route, continuation, source identities
and signoff reports are retained separately in the investigation.

`FPGA_THREADS` caps the supervisor before project/IP/report work;
`FPGA_SYNTH_THREADS`/`FPGA_IMPL_THREADS` inherit it and hooks apply them to workers,
including implementation initialization. Limits are 1–8. Example:

```bash
make fpga-build MODEL=mnist PARALLELISM=4 FPGA_THREADS=2 FPGA_SYNTH_THREADS=1 FPGA_IMPL_THREADS=6
```

Thread settings affect project identity/reuse. Lower limits trade memory/runtime;
resource/timing equivalence and memory savings require measurement.

Synthesis/implementation already serialize in separate workers (`launch_runs -jobs 1`).
For `fpga-build`, the supervisor exports synth checkpoints/reports after the
implementation worker exits, also on failure, avoiding concurrent synth-netlist/
report heap retention. `fpga-synth` exports immediately. Reports, timing gates and
directives remain; reopening both designs with `fpga-project-check` can need
substantial memory.

Worker `Memory (MB): peak` excludes aggregate supervisor/helpers/runtime/guest OS.
The preserved 2026-10-22 MNIST P=8 failure used six synthesis processes, 8,306 MB
guest RAM/no swap, reached 83 MB free and died before reports/implementation.
This is consistent with exhaustion, not a confirmed kernel OOM without its record;
P=8's larger workload lacks accepted physical support. Lower threads do not ensure
fit. Compare identical RTL/model/P/tools/constraints/VM resources, capturing aggregate
guest/container memory and run logs plus utilization/routed timing. Docker-client
host timing is not guest RSS. No full comparison/quantified saving is established.

### Failure logs and cleanup

Invocations retain `board/logs/<flow>-<time>-<pid>.log` and project `.runs/` logs.
Preparation/build failures invalidate acceptance, retain diagnostics and return
nonzero through Make.

`fpga-clean` removes only a selected marked generated Vivado tree, including logs/
IP/results; it refuses unsafe/unmarked paths. Other model/P trees, RTL/parameters,
models/references and campaigns outside that tree remain. Root `make clean`
removes all generated models/references, shared RTL/parameters, Scala/simulation,
Vivado/legacy OOC and **all campaigns under `build/`**, preserving tracked fixtures/
READMEs; `clean-all` also removes datasets. Run cleanup separately from active builds/
campaigns. [Cleanup ownership](development.md#cleanup-ownership) defines custom-path
limits; normal builds retain reuse checks.

## Platform tools

Install/setup checks are in [requirements](requirements.md#fpga-tools-and-installation-checks).
Runtime-specific configuration is:

| Platform | Runtime / programming settings |
| --- | --- |
| Linux/WSL native | `FPGA_VIVADO_LINUX=vivado` |
| Windows GNU Make/Bash | `FPGA_VIVADO_WINDOWS=C:/Xilinx/2026.1/Vivado/bin/vivado.bat` |
| macOS Docker | `vivado/docker/vivado-docker`; image `vivado-runtime:2026.1-rosetta`; volumes `vivado-2026.1` / `vivado-2026.1-user`; settings `/opt/Xilinx/2026.1/Vivado/settings64.sh`; license `~/.licenses/xilinx/Xilinx.lic` |

Override corresponding `FPGA_DOCKER_*`/`FPGA_LICENSE_FILE`; choose explicitly with
`FPGA_RUNTIME=docker|native`. The wrapper checks service/image/volumes/license/settings
without installing/starting services. Hardware-manager `FPGA_HW_SERVER`,
`FPGA_HW_TARGET`, `FPGA_HW_DEVICE` must select exactly one device; macOS uses
`FPGA_OPENFPGALOADER`.

Current macOS/Colima has no GUI launching: `fpga-gui` prints the exact host `.xpr`
and headless-check command, then fails without X11. Use
`make fpga-build fpga-project-check MODEL=mnist PARALLELISM=4`. Native Linux/Windows
requires a graphical Vivado installation and opens the same checked project;
batch validation does not establish visual GUI behavior.

## Smoke test and limits

For infrastructure changes, the [test-selection table](testing.md#select-tests)
identifies mocked physical orchestration, Make and Vivado integration suites;
they access no hardware. After reviewing those results, an already programmed,
known `mnist_int8` P=4 Mini can be checked with:

```bash
make verify-uart MODEL=mnist PARALLELISM=4
```

Inspect `summary.md`, exact outputs and zero protocol errors; FPGA configuration
is untouched. When build/SRAM programming is authorized, the single-configuration
smoke command is:

```bash
make fpga-verify MODEL=mnist PARALLELISM=4 FPGA_RECOVERIES=0
```

Inspect identities, routed timing, programming and every vector before a separately
requested sweep. Documentation/infrastructure validation starts no campaign.
Graphs must satisfy the single-chain/operator constraints; unsupported graphs
fail elaboration with logs. Capacity/timing/numerics need matching builds/physical
tests. Saved Vivado 2026.1 report parsing fails closed on missing/changed text.
CDC/methodology reports require review: the asynchronous UART pin can show CDC-1
despite its first-stage exception. Automated acceptance is neither general CDC
signoff nor an electrical metastability measurement. [Archived evidence](archive/README.md)
retains historical measurements; retired bring-up recipes are not current procedures.
