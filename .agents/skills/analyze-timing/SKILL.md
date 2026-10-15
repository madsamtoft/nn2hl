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

## Reproducible baseline and candidate

Preserve each run's reports, logs and relevant checkpoints in separate locations before another run overwrites them. Record a small comparison alongside the evidence; do not introduce a benchmarking framework or run extra FPGA stages just to populate it.

For each run, identify:

- Git revision and working-tree state, including the diff or its identity for uncommitted changes.
- The `reference.json` path and hash used for functional validation. Reuse its model, ONNX/JSON/parameter hashes, reference source, seed, precision and ONNX Runtime policy/version; verify that they match the artifacts being tested. Identify saved input vectors too, particularly for unseeded runs. Legacy references without a manifest have unverified provenance until checked.
- Parallelism, batch/shape configuration, top and generation arguments, including clock/baud settings and verification flags. Record identities of generated RTL, BlackBox resources and memory initialization files; distinguish RTL emitted for simulation from saved FPGA RTL.
- Actual Vivado version/build, FPGA part/speed grade, active constraints and their ordering/scopes, synthesis/implementation settings and flow stage. Preserve the effective constraint sources, not just a clock-period label.
- Simulation backend/tool version, vector count, exact comparison result and measured execution cycles. Define the measurement boundary (setup, input, compute, output, stalls, UART); watchdog bounds and parallelism projections are not measurements.

Compare evidence separately:

| Claim | Evidence |
| --- | --- |
| Numerical semantics | Original-ONNX versus integer results, first divergence, and explained approximations |
| Hardware function | Exact operator/node/model simulation results and protocol checks |
| Resource mapping | LUT, FF, BRAM and DSP utilization, hierarchy and synthesis messages; label synthesis versus routed counts |
| Routed timing | WNS/TNS, hold slack/violations, critical-path endpoints/delay, and applicable closure checks under the full constraints |
| Execution performance | Measured cycles, latency and throughput under the stated interface, stalls and clock; state resource/latency tradeoffs |

List every intentional configuration difference before interpreting baseline/candidate deltas. Do not attribute changes from different models, RTL, tools, constraints or flow stages solely to an optimization. Record missing evidence as unverified; a synthesis estimate or improved WNS alone does not establish routed closure or faster execution. Reuse the existing reference manifest rather than duplicating its metadata logic; propose substantial build-manifest automation separately.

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
