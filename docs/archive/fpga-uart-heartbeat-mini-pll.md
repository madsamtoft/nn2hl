# Shengteng Mini PLL UART heartpacket

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](../fpga.md) and [verification history](../fpga.md).

This isolated diagnostic adds the existing Tcl-generated PLL to the physically
verified Mini native heartpacket. The known-good native image remains at
`build/uart-heartpacket-mini-20261018-135218-649189/implementation/board/uart_heartpacket.bit`,
SHA256 `d4b5604743c459a9bb990971e038a74c5b3cdb5b37238ad88de589e53c39d124`.
Its physical evidence is in
`build/fpga-mini-physical-20261018-140500-505211/REPORT.md`.

`top.UartHeartpacketMiniPllTop` uses `fpga.ClockGenerator` and the unchanged
`vivado/scripts/clock_ip.tcl`. W19 is the 50 MHz input; the single generated
domain is 100 MHz; TX is V17. The existing Mini XDC is reused. Neither external
RESET nor UART RX has logic fanout. Their polarity/receive operation remains
unverified; the successful native heartpacket does not establish those paths.

PLL reset is tied inactive so the Wizard starts from FPGA configuration.
PLL `locked` drives the existing diagnostic's active-low reset input.
Loss of lock asynchronously asserts its two reset-release flops; release takes
two generated-clock edges. Downstream state uses the existing synchronous reset.
No external-reset assumption or extra input-clock startup counter is needed.
The reset flops must be present with INIT=1 and ASYNC_REG in the implementation.

The same diagnostic sequencer instantiates the unchanged UartTx at **100 MHz /
115200**, giving **868 clocks per bit**. Its heartpacket interval is
**100,000,000 cycles**. Default native Mini/Pro timing remains 50 MHz/434 cycles
per bit. This diagnostic contains no neural-network model or tensor bridge.

From the repository root:

```bash
trial_dir="build/uart-heartpacket-mini-pll-$(date +%Y%m%d-%H%M%S)"
make fpga-uart-heartpacket-mini-pll \
  FPGA_HEARTBEAT_PLL_RTL_DIR="$trial_dir/rtl" \
  FPGA_HEARTBEAT_PLL_BUILD_ROOT="$trial_dir/implementation"
make fpga-uart-heartpacket-mini-pll-sim \
  FPGA_HEARTBEAT_PLL_RTL_DIR="$trial_dir/rtl" \
  FPGA_HEARTBEAT_PLL_BUILD_ROOT="$trial_dir/implementation"
```

These targets do not program the board or generate model RTL. They fix the
diagnostic to 50→100 MHz PLL, Mini XDC, and independent output directories.
`clock-output-hz.txt` records the UART clock so the existing Tcl stale-frequency
check applies. `FPGA_ASYNC_IO_TCL` defaults to the existing production constraints;
this diagnostic selects `vivado/clocking/heartpacket_async_io.tcl`, which checks
the two reset flops, marks ASYNC_REG, excludes only their asynchronous PRE pins
and asynchronous UART TX, and retains all internal timing.

The vendor XSim test uses the real generated PLL and actual emitted top. It
checks lock/startup, output periods, exact two-edge reset release, three full
real-baud UART bursts, unused RESET/RX toggles, counter rollover, and cancellation
and restart on injected lock loss while the clock runs. It advances the long
silent counter interval to keep vendor simulation short; it does not simulate
an entire second between bursts. A separate native run of the emitted 100 MHz
heartpacket leaf verifies the full 100,000,000-cycle period without acceleration.
The native run does not model the PLL; the vendor test supplies that coverage.

Retain the bitstream, SHA256, vendor simulation marker/log, full-cadence native
results, routed clock/PLL properties, reset INIT/placement evidence, utilization,
setup/hold/pulse-width timing, route status, CDC, DRC and methodology reports.
Simulation and route results do not constitute physical PLL verification.

Obtain separate explicit SRAM approval for the exact PLL image/hash. After
successful loading and DONE/ISC_DONE status, run the existing six-second
receive-only listener at 115200 on the enumerated CH340 endpoint. Require exact
`55 aa 00 ff` patterns repeating approximately once per second and report the
capture before proceeding to Mini model inference. Preserve the native fallback;
do not program flash or alter jumpers.
