# Timing-first pipelining investigation

Start with [REPORT.md](REPORT.md) for the current outcome, candidate disposition
and promotion gate. Existing 21 November evidence remains in
[the prior investigation](../small-resnet-parallel-20261121/REPORT.md).

- [ARCHITECTURE_AUDIT.md](ARCHITECTURE_AUDIT.md): complete component inventory.
- [DESIGN.md](DESIGN.md): token ownership, latency, stalls, reset and physical commit.
- [TIMING_ANALYSIS.md](TIMING_ANALYSIS.md): routed paths, distribution and integrity review.
- [VERIFICATION.md](VERIFICATION.md): strict cohorts, directed checks and cycle counts.
- [final-production.patch](final-production.patch): promoted source, build setting, tests and documentation.
- [recommendations.md](recommendations.md): narrowly scoped future margin targets.
- [production-route-hook/checkpoint-receipt.json](production-route-hook/checkpoint-receipt.json): qualified checkpoint and bitstream identities.
- [comparison.csv](comparison.csv): simulation, synthesis, placement and route measurements.
- [commands.json](commands.json) and [analysis-tools](analysis-tools/): reproduction.

The preserved timing-model parameters differ from the current root export.
Their identities and results are kept separate. Candidate source patches,
verification logs, isolated workspaces, Vivado projects, reports and checkpoints
are retained here. Consult the report before applying any experimental patch.
No board programming is part of this work.
