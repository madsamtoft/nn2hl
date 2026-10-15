# Vivado workflow guidance

Read `docs/fpga.md` and the relevant `scripts/` sources before choosing commands. Run Make from the repository root. Root `fpga-*` build targets regenerate RTL; direct `make -f vivado/Makefile ...` reuses existing RTL. Inspect reports/checkpoints first and run only the stages needed for the requested evidence.

## Skill selection

Use the root table to load one primary skill:

- [`vivado-analysis`](../.agents/skills/vivado-analysis/SKILL.md): interpret existing reports and identify missing evidence.
- [`vivado-synth`](../.agents/skills/vivado-synth/SKILL.md): synthesis options, hierarchy, RAM/ROM/DSP inference, and resource mapping.
- [`vivado-impl`](../.agents/skills/vivado-impl/SKILL.md): placement/routing directives, congestion, and stage-appropriate physical optimization.
- [`vivado-timing-closure`](../.agents/skills/vivado-timing-closure/SKILL.md): an authorized iterative closure task; consult the other guides only for the next needed activity.
- [`analyze-timing`](../.agents/skills/analyze-timing/SKILL.md): map a measured path to the responsible Chisel source when source diagnosis or changes are needed.

## Applicability and evidence

- The four Vivado guides are community-maintained summaries of AMD documentation (`skills-lock.json` records their source), mainly for Vivado 2025.2. Project defaults name 2026.1 and Artix-7 `xc7a200tfbv484-1`; verify the actual tool version, part, command help, design state, and matching AMD documentation before applying options. UltraRAM, SLR/Laguna, and newer-family features/examples do not apply to this default target.
- `vivado-tcl`, `vivado-constraints`, `vivado-debug`, and `vivado-sim` are not installed project skills. Their names in upstream guides are optional recommendations, not callable dependencies. Use existing project scripts and official AMD references for uncovered tasks. RapidWright/helper examples also require an available, documented implementation.
- Treat percentage gains, fanout/congestion thresholds, fixed device coordinates, and residual-slack rules in the guides as hypotheses. Do not dismiss checkpoint compatibility warnings or infer a valid timing exception from a report color or clock enable alone; verify tool support and the actual clock/path contract.
- Preserve the full intended constraints, including justified asynchronous UART/reset treatment and any IP constraints. Keep UART elaboration frequency and board clock constraints consistent; changing only `FPGA_CLOCK_PERIOD_NS` affects OOC synthesis, not the board clock or generated UART divisor.
- Separate OOC synthesis estimates from board implementation results. `scripts/build.tcl` records setup/hold reports and rejects negative setup/hold slack by default; that gate alone does not establish complete closure. Review pulse width, unconstrained endpoints, exceptions, route status, and applicable CDC, methodology, DRC, and bus-skew evidence before claiming closure. State any missing checks and the acceptance margin used.
- For comparisons, retain baseline/candidate reports and checkpoints with source revision/working changes, model/parameter identity, precision, generator configuration, tool version, part, full constraints, directives, and flow stage. Outputs reuse configuration paths, and `vivado/messages/` contains only the latest run. Record LUT/FF/BRAM/DSP use, setup/hold/pulse-width metrics, cycles, and latency/throughput tradeoffs relevant to the claim.
- Label a slack-derived Fmax as an estimate only for an applicable same-clock setup path; it is not a measured board frequency or throughput. Prefer comparable routed results and test functional changes using `docs/testing.md` before claiming an optimization.
