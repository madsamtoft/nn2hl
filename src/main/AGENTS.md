# Hardware generation

Follow root [invariants and skill selection](../../AGENTS.md). Before changing
module ownership, read [architecture](../../docs/architecture.md).

- Keep arithmetic in scalar operators, traversal in `control/`, stage planning
  and connections in `generator/`, and RAM ownership in `memory/`.
- Trace inferred widths, muxes and storage back to Chisel or BlackBox resources;
  regenerate outputs after fixing sources. Preserve latency and handshake/reset
  contracts. Ordinary Scala edits need no vendor implementation run.
