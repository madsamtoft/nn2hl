General information available in repository root `AGENTS.md` file

## Vivado Integration

- Vivado is installed at:
  /mnt/games/Xilinx/2026.1/Vivado/bin/vivado
- Use the `vivado-mcp` MCP server when tasks require
  Vivado-specific inspection, Tcl execution, synthesis,
  implementation, timing analysis, or simulation.
- Prefer relevant AMD Ross skills for Vivado workflows.
- Use existing repository build scripts and project
  configuration rather than creating parallel flows.
- For analysis tasks, prefer read-only Tcl commands.
- Do not regenerate projects, launch expensive builds,
  or modify constraints unless the task requires it.
- Never assume synthesis, implementation, or timing
  succeeded without checking the actual reports.