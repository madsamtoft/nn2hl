---
name: analyze-timing
description: Trace Vivado critical paths to generated Chisel and diagnose source-level timing regressions or requested RTL optimizations. Use vivado-analysis for report interpretation alone.
---

# Trace timing to Chisel

Start from the worst reported setup path: startpoint/endpoint, delay, WNS, logic
levels and dominant operations. Map RTL/synthesized names back to Chisel and find
the dependency causing the path; module size/warnings alone do not identify it.
Compare equivalent target/constraints/model/tools before attributing a regression.

## Evidence and comparison

Preserve reports/logs/checkpoints before rerunning. For baseline/candidate claims,
use the identity/result checklist in
[reproducible comparisons](../../../docs/fpga.md#reproducible-comparisons): source/diff,
reference manifest/vectors, elaboration, actual tools/constraints/stage, functional
results, resource counts and measurement boundaries. Reuse manifest metadata;
missing evidence stays unverified. Do not run extra stages just to populate a table
or introduce benchmarking/manifest infrastructure as part of path diagnosis.

## Source changes and verification

Change logic only when optimization is requested. Remove unnecessary combinational
dependencies; add a pipeline boundary only with acceptable latency/handshake changes.
Preserve function, supported P and ownership. Consult
[architecture](../../../docs/architecture.md#flow-and-source-boundaries) if ownership
changes, and [test selection](../../../docs/testing.md#select-tests) for affected
functional checks before relying on synthesis.

For changed code, regenerate the relevant report under equivalent settings. Compare
delay/WNS, logic depth and endpoints, check whether the bottleneck moved, and report
resource/latency tradeoffs. Existing-report analysis needs no tests/resynthesis;
improved WNS or a synthesis estimate alone establishes neither routed closure nor
faster execution. Use another installed skill only when work crosses into its scope.
