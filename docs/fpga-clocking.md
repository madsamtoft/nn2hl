# Mini FPGA clock generation

The sole physical board boundary is `ShengtengMiniTop`, with a 50 MHz input and
100 MHz PLL output. These settings and the `xc7a200tfbv484-2` part are enforced
by `vivado/config.mk`. UART defaults to 115200 baud. See [FPGA workflow](fpga.md)
for public commands, paths, verification and programming.

`fpga.ClockGenerator` is a Chisel BlackBox backed by `FpgaClockGenerator.v`.
It exposes only `clk_in`, active-high `reset`, `clk_out`, and `locked` and
instantiates the Tcl-generated `nn2hl_clock_wizard`. There is no fabric clock
multiplier or behavioral synthesis fallback. Tcl creates Clocking Wizard 6.0
with the already verified Vivado 2026.1 properties, generates the implementation
inside the build directory and verifies one PLLE2, correct input/output periods,
no unresolved blackboxes and one internal sequential clock domain.

`ShengtengMiniTop` converts the active-low RESET once and drives
`!RESET || !locked` into `FPGATop.RESET`. FPGATop owns asynchronous assertion and
two-edge synchronous release; the network, bridge and UART share that domain.
This preserves production reset behavior and PLL frequency/architecture.

`vivado/constraints/artix7_200t_mini.xdc` owns the primary 20 ns clock and Mini
pins. Generated PLL clocks come from the vendor IP. `PRIM_SOURCE=No_buffer`
avoids a duplicate primary clock; the top infers its input IBUF.
`vivado/clocking/async_io.tcl` is **required production infrastructure**. It is
sourced after synthesis, checks the exact existing RX/reset synchronizer pairs,
sets ASYNC_REG, restores the Wizard input-jitter assumption, excludes only the
asynchronous RX pin to the first sampler, asynchronous reset assertion pins and
UART TX output. Internal timing and synchronizer stage-to-stage timing remain
active. No blanket RESET exception is introduced.

The clock IP signature includes tool version, part, settings and Tcl source;
stale IP is regenerated. `clock-output-hz.txt` prevents direct Vivado builds
from silently reusing RTL with an incompatible UART divisor.

```bash
make fpga-build MODEL=mnist PARALLELISM=4
make fpga-clock-sim MODEL=mnist PARALLELISM=4
```

The retained vendor `clock_board_tb.sv` checks PLL lock/relock, output period,
reset assertion/release, UART idle and injected lock loss. Simulation does not
characterize analog clock loss or physical metastability. The automated
verification runner additionally checks routed timing/coverage before loading
SRAM. CDC/methodology warnings remain visible; see the historical
[CDC audit](cdc-uart-audit.md) for the scoped UART CDC-1 finding.

Historical Pro measurements, IP details and checksums remain in
[clocking history](fpga-clocking-history.md). Native/PLL heartbeat and echo
records remain in [verification history](fpga-verification-history.md); their
completed diagnostic implementations and Make targets have been removed.
