# Vivado work

Inspect reports first. Before running/changing a stage, consult the relevant
[FPGA workflow](../docs/fpga.md) section and Tcl. Run Make from repo
root: root build targets regenerate RTL; direct Vivado Make reuses it.

- Mini only: `ShengtengMiniTop`, `xc7a200tfbv484-2`, 50→100 MHz PLL. Retain full
  XDC, vendor IP constraints and production `clocking/async_io.tcl`. OOC period
  changes do not change UART elaboration or the board clock.
- Project defaults use Vivado 2026.1; community skills mainly describe 2025.2.
  Verify command help, part and stage before applying options. UltraRAM/SLR/
  newer-family examples do not apply to Artix-7.
- Setup/hold gates alone are not full timing/CDC signoff. Inspect pulse width,
  clock/endpoint coverage, exceptions, route, DRC, methodology and applicable CDC
  evidence. Do not infer safe exceptions from colors or clock enables.
- Keep OOC estimates, routed results and physical tests separate. Comparisons
  need source/model/precision/P/tool/constraint identities, stage and directives,
  logs/checkpoints and resource/timing measurements. Slack-derived Fmax is an
  estimate. Preserve evidence before rerunning: ordinary paths and
  `vivado/messages/` can be overwritten. Full verification uses isolated report directories.
- Upstream Tcl/constraints/debug/simulation skills are optional, not installed
  dependencies. Use existing scripts and verified vendor docs; do not install
  tools or start implementation solely to interpret reports.
