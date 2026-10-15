# Hardware generation guidance

Use the root skill-selection table; ordinary Scala/Chisel edits do not require a Vivado skill. Read `docs/architecture.md` before changing generator, storage, traversal, or scheduling boundaries.

- For synthesis quality or memory/DSP inference, use [`vivado-synth`](../../.agents/skills/vivado-synth/SKILL.md). Map relevant emitted RTL and inferred primitives back to Scala or `src/main/resources/`; change those sources and regenerate.
- For a measured critical path or timing regression, use [`analyze-timing`](../../.agents/skills/analyze-timing/SKILL.md). Add `vivado-analysis` only when report interpretation needs it, or `vivado-impl` when the evidence points to physical implementation.
- For a new supported operator, use [`add-operator`](../../.agents/skills/add-operator/SKILL.md); for numerical divergence, use [`debug-reference-mismatch`](../../.agents/skills/debug-reference-mismatch/SKILL.md).

When changing hardware structure:

- Distinguish Scala elaboration-time shape/configuration calculations from runtime Chisel arithmetic and selection. Check widths, signedness, singleton/non-power-of-two dimensions, and stage-dependent muxes before assuming a generator expression is cheap hardware.
- Preserve synchronous memory read latency, enables, initialization, and read/write behavior across Chisel and BlackBox resources. An inference attribute or passing simulation does not establish BRAM/DSP mapping; inspect the relevant synthesis log and utilization report when mapping is the objective.
- Preserve valid/ready behavior, output stability under stalls, `last`/group metadata, and final-write ownership when adding pipeline registers or sharing resources. Follow `docs/testing.md` for focused validation before measuring QoR.
- Compare equivalent model artifacts, numerical precision, configurations, targets, constraints, and tool settings. Report functional results separately from inferred resources and routed timing, including latency/throughput costs; a synthesis estimate alone does not establish a clock-frequency improvement.
