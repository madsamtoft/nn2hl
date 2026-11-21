---
name: debug-reference-mismatch
description: Debug exact numerical mismatches between generated Chisel hardware and software references in node or model verification.
---

# Debug a reference mismatch

Preserve failing data/artifacts and logs; reproduce the narrowest failing test.
Distinguish missing/stale data, compilation and timeout from numerical failure.
Read [preflight](../../../docs/testing.md#provenance-preflight-and-legacy-compatibility)
for provenance failures; use the failing suite reported by the test command.

1. Locate the earliest divergent expanded node/tensor; downstream compensation
   hides the cause. `make test-nodes MODEL=<model_name> PARALLELISM=1` checks **all**
   expanded nodes with saved data, not a selected single node.
2. Compare exact integer inputs, weights/biases, accumulators, zero points/scales,
   requantization, rounding and saturation. Check configuration/parameter identity.
   Do not substitute floating tolerance unless the operation explicitly requires it;
   known approximations are in [numerical limits](../../../docs/architecture.md#quantization-and-numerical-limits).
3. For order/index errors, follow `control/` traversal into
   `generator/MemoryHandler.scala` / `BankedReadDispatcher.scala`. For missing,
   duplicate or shifted values, inspect accepted valid/ready beats and tensor
   lifetimes in `ModelExecutor` before changing release. Use the
   [source map](../../../docs/architecture.md#flow-and-source-boundaries) as needed.
4. Fix the earliest cause, rerun the focused failure, then relevant model checks
   for shared execution changes.

For intentionally new/replaceable cohorts, `make reference-only MODEL=<model_name>`
uses existing artifacts; preserve trusted/failing data and match precision first.
Stale vectors need matching artifacts or justified replacement, not regeneration
merely to clear a failure. [Oracle policy](../../../docs/testing.md#oracle-selection-and-vector-layout)
distinguishes integer node data from ONNX final-output expectations.
