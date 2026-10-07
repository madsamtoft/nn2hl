---
name: analyze-timing
description: Analyze Vivado timing results and improve critical paths in generated Chisel. Use when investigating setup timing, WNS, critical-path delay, or timing regressions.
---

# Timing Analysis

Identify the Chisel logic responsible for a critical path. Change it when optimization is requested.

Read `docs/architecture.md` when the proposed fix affects architectural boundaries.

## Investigation

Start from the reported worst setup path.

For regressions, compare reports from equivalent FPGA targets, constraints, models, and tool settings before attributing the change to Chisel logic.

Identify:

- startpoint
- endpoint
- path delay
- logic levels
- major combinational operations in the path

Map generated RTL or synthesized signal names back to the responsible Chisel modules.

Do not optimize based only on module size or synthesis warnings.

Determine what dependency creates the critical path before changing code.

## Changes

Remove unnecessary combinational dependencies; consider a pipeline boundary only when latency and handshake changes are acceptable.

Preserve:

- functional behavior
- stream handshake semantics
- supported parallelism
- current architectural ownership

## Verification

For code changes, select affected functional tests using `docs/testing.md` before relying on synthesis results.

Then regenerate the relevant timing report with equivalent settings. Analysis of existing reports alone does not require tests or resynthesis.

Compare before and after:

- critical-path delay
- WNS
- logic depth
- startpoint and endpoint

Also check whether the modification moved the critical path elsewhere.

Report both the timing improvement and any meaningful resource or latency trade-off.
