# Optional additional HDL sources

The current physical top is `ShengtengMiniTop`, emitted by `make compile-model`.
It wraps internal `FPGATop` with the existing 50→100 MHz PLL and lock/reset
handling. Mini is the sole supported board target; generic/custom top overrides
are rejected by `vivado/config.mk`.

`vivado/scripts/project.tcl` loads Verilog/SystemVerilog/VHDL in this directory alongside the
generated RTL. It is an optional source directory, not an alternative board
selection mechanism. Keep production BlackBox resources in `src/main/resources/`
and vendor clock generation in Tcl. See [FPGA operation](../../docs/fpga.md).
