# Hardware generation guidance

Use the root skill-selection table; ordinary Scala/Chisel edits do not require a Vivado skill. Read `docs/architecture.md` before changing generator, storage, traversal, or scheduling boundaries.

- For synthesis quality or memory/DSP inference, use [`vivado-synth`](../../.agents/skills/vivado-synth/SKILL.md). Map relevant emitted RTL and inferred primitives back to Scala or `src/main/resources/`; change those sources and regenerate.
- For a measured critical path or timing regression, use [`analyze-timing`](../../.agents/skills/analyze-timing/SKILL.md). Add `vivado-analysis` only when report interpretation needs it, or `vivado-impl` when the evidence points to physical implementation.
- For a new supported operator, use [`add-operator`](../../.agents/skills/add-operator/SKILL.md); for numerical divergence, use [`debug-reference-mismatch`](../../.agents/skills/debug-reference-mismatch/SKILL.md).

For a review of Chisel elaboration, inferred hardware structure, or obsolete module boundaries, use [`review-chisel-inference`](../../.agents/skills/review-chisel-inference/SKILL.md). It owns the structural review checklist; ordinary edits still preserve arithmetic, memory latency, protocol and architectural ownership contracts.
