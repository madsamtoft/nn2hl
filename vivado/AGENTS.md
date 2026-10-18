# Vivado work

Read [FPGA operation](../docs/fpga.md) and the relevant Tcl before selecting a
stage. Use root skill selection. Run Make from repo root: root build targets
regenerate RTL; direct Vivado Make reuses it. Inspect existing reports first.

- The only physical target is Mini `ShengtengMiniTop`, `xc7a200tfbv484-2`,
  50→100 MHz PLL. Retain full XDC, vendor IP constraints and production
  `clocking/async_io.tcl`; changing the OOC clock period does not change UART
  elaboration or the physical board clock.
- Project defaults use Vivado 2026.1; community skills mainly describe 2025.2.
  Verify actual command help, part and design stage before applying options.
  UltraRAM/SLR/newer-family examples do not apply to Artix-7.
- Setup/hold gates alone are not full timing/CDC signoff. Inspect pulse width,
  clock/endpoint coverage, exceptions, route, DRC, methodology and applicable CDC
  evidence. Do not infer safe exceptions from colors or clock enables.
- Keep OOC estimates, routed results and physical tests separate. Comparisons
  need source/model/precision/P/tool/constraint identities, stage and directives,
  logs/checkpoints and resource/timing measurements. Label slack-derived Fmax as
  an estimate. Ordinary paths and `vivado/messages/` can be overwritten; preserve
  evidence before rerunning. Full verification uses isolated report directories.
- Optional upstream Tcl/constraints/debug/simulation skills are not installed
  project dependencies. Use existing scripts and verified vendor documentation;
  do not install tools or start implementation solely to interpret a report.
