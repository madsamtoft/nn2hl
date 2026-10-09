# Additional board HDL

The default generated `FPGATop` already wraps `ModelTop` with UART and exposes
`FPGA_CLK`, active-high `RESET`, `UART1_RX`, and `UART1_TX`.
It is emitted by `make compile-model MODEL=<name> PARALLELISM=1`.

Place additional board-level Verilog, SystemVerilog, or VHDL here if you need a
different top. This directory is loaded alongside generated RTL. Set `FPGA_TOP`
to that module/entity name and provide matching constraints via `FPGA_XDC_DIR`.
A custom wrapper must handle clocks, resets, clock-domain crossings, and the
model's ready/valid tensor stream contract where applicable.

For the default top, out-of-context synthesis needs
`FPGA_CLOCK_PORT=FPGA_CLK`. See [FPGA workflow](../../docs/fpga.md) for generation,
synthesis, board builds, and programming.
