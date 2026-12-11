# Clock, reset and UART audit (2026-10-18)

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](../fpga.md) and [verification history](../fpga.md).

Baseline: `c38794d` **plus all starting working-tree changes**, including the
untracked PLL wrapper and earlier architecture/test-infrastructure repairs.
`build/cdc-uart-audit/baseline/` retains initial status, patch, source/data hashes
and fresh validation logs. Historical reports are evidence, not the baseline
for a new timing claim. No hardware programming or serial traffic is part of
this audit. Physical operation with the corrected Pro configuration remains
unverified; simulation and routing cannot establish it.

## Inventory recorded before cleanup

| Component | Decision | Reason / maintained coverage |
| --- | --- | --- |
| `fpga/Uart.scala`: timing, RX, TX | Keep | Production 8N1 transport; two existing RX stages, midpoint sampling, framing/overrun pulses and final-stop completion. |
| `fpga/TensorUartBridge.scala`: packer, serializer, bridge | Keep | Production byte/packet buffers, partial lanes, counted tensors, faults and transaction rearming. |
| `top/FPGATop.scala`, `ModelTop.scala` | Keep | Model integration and asynchronous-assert/two-edge reset release. |
| `top/ShengtengProTop.scala`, `fpga/ClockGenerator.scala`, `FpgaClockGenerator.v` | Keep | Current Pro pins, active-low reset conversion and vendor PLL boundary. |
| `top/UartHeartpacketTop.scala`, `top/UartHeartpacketSpec.scala` | Retain temporarily | Minimal independent native-50 MHz TX diagnostic; exact waveform, cadence, RX independence and reset cancellation are distinct coverage. Physical TX is unresolved. |
| `fpga/Uart50MHzSpec.scala` | Consolidate | One valid-frame test at divisor 434; fold this exact case into focused UART core coverage including the production divisor 868. |
| `scripts/fpga_uart.py`, trace/diagnostic/short-input options | Keep | Normal inference host interface plus tested raw evidence collection, early/stale/trailing traffic rejection and bounded reads/writes. Short probes are explicitly labelled and require reset. |
| `scripts/fpga_uart_capture.py` | Remove | Superseded full-request prefix/raw-capture implementation; `fpga_uart.py --diagnostic` records raw TX/RX, stale/early data, timestamps and hashes with tested no-overwrite behavior. Old script clears the RX buffer and reuses output directories. No source callers; historical commands remain evidence. |
| `scripts/fpga_uart_listen.py`, `tests/test_fpga_uart_listen.py` | Retain temporarily | Minimal receive-only heartpacket capture; no writes or buffer clears. Distinct from active model transactions. |
| `scripts/fpga_uart_sim.py`, `scripts/fpga_uart_tb.sv` | Keep | Saved-data P=1 RTL replay checks ROM initialization, accepted tensors/last markers, exact serial output and repeated complete requests. Optional accepted-stream probes localize numerical mismatches. |
| `scripts/fpga_rom_audit.py` | Keep | Reconstructs physical BRAM INIT; different purpose from UART framing or behavioral ROM checking. |
| `tests/test_fpga_diagnostics.py` | Keep | ROM reconstruction, signed byte loading, fragmented reads, bounded transactions and host CLI/raw evidence regressions. Low-level echo-read test demonstrates the intentionally unframed read primitive; guarded-transaction echo rejection covers a different layer. |
| `tests/test_uart_heartpacket_makefile.py` | Keep | Ensures isolated diagnostics cannot pick up model data/PLL or invoke programming. |
| `vivado/sim/clock_board_tb.sv`, `scripts/clock_sim.tcl` | Keep | Real vendor PLL lock/relock, clock period, reset assertion/release and injected lock-loss checks; ordinary ModelTop tests cannot replace this. |
| `vivado/clocking/async_io.tcl`, `scripts/clock_ip.tcl` | Keep | Exact synchronizer names/attributes, asynchronous interface exceptions, generated clocks and sequential-clock checks. Audit exception scope and physical connectivity separately. |
| `vivado/targets.mk`: heartpacket/clock-sim and `FPGA_HEARTBEAT_*` | Retain | Native diagnostic is still necessary; paths isolate outputs and prevent accidental data/clock-IP inclusion. Overrides are exercised by tests. |
| Legacy profile / Mini XDC | Keep | Explicit separate direct-clock workflow, still the public default. Removing supported compatibility paths exceeds UART-debug cleanup. Do not combine with Pro pins. |
| Prior captures, build directories, checkpoints, diagnostic reports and source snapshots | Keep | Historical evidence, including incorrect-board experiments. Do not reinterpret as corrected-board operation. |
| `docs/fpga-numerical-debug.md` | Keep, clarify status | Chronological diagnostic record; older pin/clock assumptions and host commands must be read as historical. |
| `docs/fpga-uart-heartpacket.md`, `docs/fpga-clocking.md`, `docs/fpga.md` | Keep, update maintained instructions | Preserve board evidence and distinguish native heartpacket from the PLL model workflow. |
| Echo hardware tops, alternate reset/clock variants, debug counters/probes | None in live production source | Git history (`f79585c`, `cbad3d1`, `c38794d`) explains UART introduction and bring-up changes. Optional probes live in the replay bench, not model hardware. |

No existing assertions need weakening. The baseline Scala inventory has only
two UART cases (native RX and heartpacket); error/backpressure/bridge behavior
needs direct regressions before calling the UART adequately covered. Focused
core and bridge tests should close those gaps rather than duplicate the full
model replay or native heartpacket.

## Hardware contract

The selected Pro XDC (`vivado/boards/shengteng_pro/board.xdc`) maps FPGA_CLK
to **W19**, active-low RESET to **N15**, UART1_RX to **P17** and UART1_TX to
**N17**, with a 20 ns input clock. The emitted UART frequency metadata is
100,000,000 Hz and the baud setting is 115200. The board build loads this XDC,
not the separate legacy Mini profile. These checks establish repository/build
configuration, not measured physical pin connectivity or oscillator frequency.

`W19 -> IBUF -> PLLE2_ADV -> BUFG -> FPGATop -> ModelTop/bridge/RX/TX`.
The other BUFG is PLL feedback. `report_clocks` lists three clock objects:
20 ns `sys_clk`, 10 ns `clk_out1_nn2hl_clock_wizard` and 20 ns
`clkfbout_nn2hl_clock_wizard`. The feedback clock is confined to the PLL;
it is not another functional domain. There are no 50 MHz fabric registers in the
model image and no functional 50-to-100 MHz data transfer. The independent
heartpacket image has only native-50 MHz fabric logic and no PLL. Neither image
uses fabric-gated clocks.

`ModelTop` passes the same implicit clock/reset to its executor; local
stage-active/restart resets are combinations of generated-domain state and
the released reset, not asynchronous board inputs. ParameterMemory BlackBoxes
also receive this clock. Source inspection finds asynchronous reset conversion
only in the two top-level release chains (model and independent heartpacket),
and no fabric `asClock` construction. The checkpoint clock-pin audit checks
every active sequential clock, excluding only clock-IP internals and unused
BRAM ports tied off by synthesis.

The active-low N15 button resets the PLL and, together with `!locked`, asserts
the two asynchronous-preset reset registers. Only their final output resets
functional logic, synchronously at the next generated edge. Reset release
takes two generated edges; functional registers first operate on the following
edge. Lock loss asserts the chain even without a running clock; downstream
synchronous registers reset on resumed edges, held until synchronized release.
The reset combiner can cause an extra reset assertion on a glitch (LUTAR-1),
but cannot bypass the release chain. Analog lock-loss detection, clock failure
and button electrical behavior require physical validation.

RX P17 enters `rxMeta` then `rxSync`; start validation and all data/stop
sampling use only `rxSync`. Both reset to idle high. The current Chisel Bool
reset lowers to OR logic on their D inputs, including **between** the two RX
registers. That logic must be inspected in the synthesized structure before
classifying CDC-1; two source register declarations alone are insufficient.
No extra stage or UART timing change is justified by a report identifier alone.

At 100 MHz, the rounded UART divisor is 868, giving 115207.373 baud (+0.0064%).
The native heartpacket/RX diagnostic uses 434 at 50 MHz, with the same relative
error. Frames are idle-high, one low start, eight LSB-first data bits, one high
stop. RX checks the start midpoint and stop midpoint; TX `done` follows the
entire stop bit. The bridge counts accepted bytes/lanes and rearms only after
the final transmitter `done`, not when the model produces or TX accepts the
last byte. `simple_mnist_int8` metadata describes 784 request and 10 response
bytes; no completion byte is generated.

## Validation and report findings

The fresh baseline passes **366 Scala cases / 44 suites** and **98 Python
cases / 12 modules**, confirming the reported starting results. Older documents
reporting 95/96 Python or 365 Scala cases describe earlier snapshots; their
original evidence remains intact.

### Fresh synthesis inspection

Vivado 2026.1 build 6511674, `xc7a200tfbv484-2`, `simple_mnist_int8`, P=1,
precision 32/24, PLL 50-to-100 MHz, six implementation threads, physical
optimization enabled. Existing saved model artifacts were absent from
`artifacts/`; copies recovered from the retained numerical-investigation
snapshot match all recorded model/parameter hashes in
`/tmp/nn2hl-audit/baseline-fpga-inputs.json`. No production-model training or
saved-vector regeneration was performed.

| Finding | Exact boundary / clocks | Classification and justification |
| --- | --- | --- |
| CDC-1, Critical, one endpoint | `UART1_RX -> design_/bridge/receiver/rxMeta_reg/D`; asynchronous input port to `clk_out1_nn2hl_clock_wizard` | **Correctly synchronized but not recognized by Vivado.** Both registers are FDRE with ASYNC_REG=1. First-stage Q has one immediate load, `rxSync_i_1/I1`, and one sequential endpoint, `rxSync_reg/D`. The intervening LUT2 is exactly OR with `modelReset` (INIT=E), not data-dependent gating or another asynchronous input. When operating, reset is held low and the LUT passes RX stage 1 to stage 2; during reset it forces idle high while the receiver FSM is reset. Only stage 2 reaches start/data/stop logic. Interstage timing is enabled. This finding remains without waiver; routed placement/timing are recorded below. |
| CDC-9, Info, one endpoint | `RESET -> design_/modelReset_resetMeta_reg/PRE`; asynchronous button to the same generated clock | **Expected asynchronous boundary, recognized reset synchronizer.** Two FDPE registers, ASYNC_REG=1, first Q directly to second D, first Q has no other load. Both PRE pins receive the request; only final Q resets the design. |
| PLL LOCKED reset request (not a separate CDC row) | `clockGenerator/clock_ip/inst/plle2_adv_inst/LOCKED -> design_/modelReset_resetMeta_reg/PRE` and `design_/modelReset_reg/PRE` | **Expected asynchronous control boundary.** Synthesized endpoint traversal proves no raw LOCKED data/reset fanout into functional registers. CLOCKING report coverage alone would miss this reasoning. |
| External button reset to clock primitive | `RESET -> clockGenerator/clock_ip/inst/plle2_adv_inst/RST` | **Expected asynchronous clock-IP reset.** Polarity absorbed by IS_RST_INVERTED=1; physical active-low button remains correct. |
| LUTAR-1 | Button/lock LUT drives the two reset PRE pins | **Expected reset methodology advisory.** Neither request is used as a fabric clock. A glitch can assert another reset; release still traverses the chain. Button bounce and physical lock-loss behavior remain board-validation items. |
| `check_timing` RESET missing input delay, HIGH after cleanup | Physical `RESET`; no synchronous source clock | **Expected asynchronous interface boundary.** Removing the blanket source exception changes this port's reporting from MEDIUM to HIGH. Its recovery/removal paths end at the two explicitly excluded PRE pins. PLL RST is not itself a recovery/removal endpoint; its asynchronous RST-to-LOCKED arc also leads only to these PRE pins. Both fresh CDC reports still recognize CDC-9 and both timing summaries have zero unconstrained internal endpoints. Do not add a fictitious input delay or restore a blanket cut to change this label. |

The reconstructed RX topology explains the unrecognized synchronizer. Removing
its reset logic solely to change the CDC report would change production reset
behavior and implementation. This audit retains both stages, their attributes,
their exact latency and the warning. It does not claim a numeric MTBF from an
Artix-7 timing report. AMD documents the role of
[ASYNC_REG](https://docs.amd.com/r/en-US/ug912-vivado-properties/ASYNC_REG) and
the [single-bit synchronizer topology](https://docs.amd.com/r/en-US/ug906-vivado-design-analysis/Single-Bit-Synchronizer).

The fresh routed baseline puts RX stages at `SLICE_X10Y131` (AFF/A5FF) and the
two reset stages at `SLICE_X0Y138` (A5FF/AFF). RX stage 1 still has just one
load and its reset OR LUT shares the RX slice. Interstage hold slack is
+0.238 ns with 0.369 ns min data delay, including the LUT. Both original
and final constraints time this interstage path; only the pin-to-first-D
asynchronous entry is excluded. The routed clock-interaction table contains
only the generated clock's timed self-pair, with no cross-domain fabric path.
`check_timing` reports no unclocked registers, loops, multiple clocks or
unconstrained internal endpoints. Its missing-delay entries are precisely
RESET/RX/TX, each with the documented asynchronous exception.

The final routed candidate has the same cells, fanout, attributes and slice
locations. Its RX interstage **setup slack is +9.038 ns**, with 0.973 ns max
data delay; hold remains +0.238 ns. Detailed fresh baseline and candidate CDC
reports have the same two rows above. The reset-port reporting change is
explicitly retained rather than hidden.

A separate timing-arc query confirms **one** PLL RST arc, `RST -> LOCKED`
(`Reg Set/Clr`), rather than an absence of all timing arcs. `report_timing
-from RESET` ends at the reset synchronizer PRE with `Timing Exception: False
Path`, as intended. Reset stage-1-to-stage-2 setup remains timed at **+8.666 ns**;
the worst path from the released reset to functional logic is timed at
**+4.620 ns**. No blanket reset exception is needed for either the direct
button assertion or the lock-mediated assertion. The reset query and its raw
reports are retained under `candidate/inspect-reset*` and `candidate/reset-*`.

Keep configuration-voltage **CFGBVS-1** separate: no verified board
configuration-bank voltage/strap evidence is supplied by these reports, and
this audit sets neither CFGBVS nor CONFIG_VOLTAGE. Existing DSP input/output
pipeline DRC advisories and RAM SYNTH-6/SYNTH-16 methodology advisories are
outside CDC and are retained. No warning suppression, waiver or asynchronous
clock-group constraint was introduced.

### Matched FPGA results

Both isolated builds completed synthesis, placement, routing and bitstream
generation. The input/model/precision/clock/part/directives match; the only
timing-exception change removes the redundant RESET source cut. There is no
FPGA area or timing improvement claim.

| Routed measurement | Fresh baseline | Final candidate |
| --- | ---: | ---: |
| Input / functional generated period | 20 / 10 ns | 20 / 10 ns |
| Setup WNS / TNS | +2.460 / 0 ns | +2.460 / 0 ns |
| Hold WHS / THS | +0.084 / 0 ns | +0.084 / 0 ns |
| Pulse-width worst / total violation | +4.500 / 0 ns | +4.500 / 0 ns |
| LUT / FF | 599 / 542 | 599 / 542 |
| RAMB36 / RAMB18 / DSP | 20 / 3 / 8 | 20 / 3 / 8 |
| PLL / MMCM / BUFG | 1 / 0 / 2 | 1 / 0 / 2 |
| Unconstrained internal endpoints | 0 | 0 |
| Verified functional sequential clock pins | 579 | 579 |
| Fully routed nets / routing errors | 1,626 / 0 | 1,626 / 0 |

All **57 production Scala files and both Verilog resources** are byte-identical to the starting
working tree. Fresh baseline/candidate `ShengtengProTop.sv`, both Verilog
resources and UART frequency metadata are also byte-identical. This is source
and emitted-RTL identity, simulation and matched implementation evidence, not
a formal-equivalence or physical-board claim. Original production/Vivado
sources were retained with hashes checked against the manifest captured before
editing. Read-only checkpoint inspection reports a non-default
`general.maxThreads` setting on reopening a six-thread checkpoint in a default
report process; tool build/part match and the original checkpoint timing is
restored. No checkpoint conversion or warning waiver is applied.

### Functional verification

The focused UART run passes **15 cases / 3 suites**. Strict two-vector
`ci_chain_int8` model/node/loader checks pass all 14 cases at each of P=1/2/4.
All **72 named cycle measurements** match the retained architecture-audit
baseline (24 per P). The actual 100 MHz/115200 saved-`simple_mnist_int8` RTL
replay passes two complete requests with a 783-byte prefix pause, exactly 20
serial response bytes and no completion byte. All **47 ROM/model/UART/
transaction transcript records** match its fresh baseline, including cycle
positions. This explicit-HEX replay does not attest legacy vector provenance.

The real-vendor PLL board simulation passes startup with the button released,
100 output periods, asynchronous reset assertion, exact two-edge release,
injected lock loss, button reset/relock and UART idle. These are digital
simulation checks, not physical oscillator/reset/UART measurements. The
post-cleanup Python run again passes all **98 cases / 12 modules**.

The complete post-cleanup Scala run passes **379 cases / 45 suites**, with no
failures, aborts or skips. CI's existing discovery/report checker confirms the
exact suite set, positive complete reports and all 11 model nodes. Every JUnit
report is newer than this run's start; partial or stale reports are not used
to establish completion. This run also includes the final bridge case that
starts the next request immediately after the preceding final stop bit.
Its 24 P=1 cycle measurements again match both the fresh baseline and the
retained audit; together with the strict P=2/4 runs, all 72 are unchanged.

The original single-JVM command was used for both full runs, with existing
fixtures/references and serial suites:

```bash
sbt -J-Xms256m -J-Xmx1G -Dsimulator=verilator -Dmodel=ci_chain_int8 -Dtests=2 -Dparallelism=1 -DreferenceSource=integer -Dnn2hl.verify=true -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 ciDiscover test
python3 -B -m ci.run_scala model --parallelism 2
python3 -B -m ci.run_scala model --parallelism 4
```

One first P=4 run failed before simulation: the native archive/link step
reported a missing Verilator deplist temporary file/archive and unresolved
`VNodeTop` symbols. Its log, JUnit report and generated build are preserved.
Rerunning from a fresh generated directory passes all 14 cases and all 24 cycle
comparisons without source, compiler-option or assertion changes. This does
not establish the underlying cause of that native build failure. An intentional
conversation interruption ended the first complete post-cleanup Scala run;
its partial log/reports are retained separately from the complete rerun.

Evidence is under the ignored `build/cdc-uart-audit/` directory: baseline and
candidate FPGA projects/checkpoints/bitstreams, `candidate/final-audit/`, vendor
simulation and its pass marker, full/focused logs and JUnit reports, per-P cycle
comparisons, the 47-record UART comparison, source/RTL identity manifests and
bitstream SHA256s. Archive this directory separately to share it. Fresh board
RTL is isolated under `generated/cdc-uart-audit/{baseline,candidate}/`.
`git diff --check` passes. No clean CDC signoff, numerical MTBF, configuration
voltage compatibility or physical UART operation is claimed.

### Changes and maintained workflows

- Removed only the superseded active capture script; use
  `python3 scripts/fpga_uart.py --port PORT --model artifacts/simple_mnist_int8/model.json --input INPUT.hex --diagnostic NEW_DIR`.
  Add `--diagnostic-prefix 16 --guard-seconds 0.15 --timeout 2` for the old
  prefix-pause capture. `--expected EXPECTED.hex` is optional in raw mode;
  diagnostic data is never interpreted as a tensor result.
- Consolidated native RX patterns into `fpga.UartSpec`, adding production baud,
  exact TX-bit/stop timing, short-start rejection, two-stage sampling latency,
  reset cancellation, output holding, framing/overrun pulses and concurrent
  consume/refill checks. Kept the heartpacket's distinct cadence/reset/RX-independence assertions.
- Added `fpga.TensorUartBridgeSpec` for previously uncovered bridge contracts:
  repeated 784/10 requests at P=1/2/4, exact serial bits with no completion
  byte, input stalls, partial packets, faults, malformed output metadata and reset
  recovery. Its accelerated divisor does not replace real-baud tests/replay.
- Strengthened the existing RTL replay to check transmit-state retention
  throughout the last frame and rearming immediately after final TX `done`.
- Removed redundant `set_false_path -from RESET`. The already targeted two
  PRE-pin exceptions cover all timed button paths. Its only other load, PLL
  RST, is not a valid recovery/removal endpoint; its asynchronous LOCKED arc
  returns to the same PRE pins. An initial attempt
  to target RST explicitly was rejected by Vivado 18-401/18-512; that failed
  build and constraint snapshot are retained. No clock groups or new ignored
  paths were added. Future synchronous button loads will be timed.
- Clocked builds now retain detailed CDC and methodology reports at synthesis
  and route. `vivado/scripts/audit_clocking.tcl` inspects a checkpoint into a
  new evidence directory, including exact fanout, cells, attributes, placement,
  interstage timing, clocks, exceptions, DRC and pulse width. It neither changes
  constraints nor writes a checkpoint/bitstream.
- Vendor board simulation now starts with the button released, so startup
  reset must come from lack of lock; the later button-reset/relock test remains.

Run focused tests from the repository root:

```bash
sbt -Dsimulator=verilator 'testOnly fpga.UartSpec fpga.TensorUartBridgeSpec top.UartHeartpacketSpec'
python3 -B -m ci.run_python
make fpga-clock-sim FPGA_PROFILE=shengteng_pro MODEL=simple_mnist PARALLELISM=1
```

For checkpoint inspection using the installed macOS Docker wrapper:

```bash
bash vivado/docker/vivado-docker -mode batch -nojournal \
  -source vivado/scripts/audit_clocking.tcl \
  -tclargs PATH/post_route.dcp NEW_REPORT_DIR
```

No historical capture/report was removed. Native heartpacket plus receive-only
listen remain the minimum physical TX diagnostic. After identified corrected
board TX, RX and full inference succeed, reconsider keeping them as lightweight
bring-up tools; they are not evidence that those physical checks already passed.
