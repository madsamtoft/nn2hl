---
name: debug-reference-mismatch
description: Debug numerical mismatches between generated Chisel hardware and software reference outputs. Use when node or model verification reports incorrect values.
---

# Debug Reference Mismatch

Follow `docs/testing.md`.

Reproduce the failure using the narrowest failing test.

Prefer:

`make test-nodes MODEL=<model_name> PARALLELISM=1`

when node verification can isolate the failure. This target checks all model nodes using existing artifacts and reference vectors; it does not select a single node. Generate missing or stale vectors first with `make reference-only MODEL=<model_name>` using matching precision settings.

## Find the first divergence

Identify the earliest node or tensor where hardware output differs from the software reference.

Do not start by modifying later nodes that only receive incorrect input.

Determine whether the mismatch is caused by:

- operator arithmetic
- quantization or requantization
- traversal or address generation
- tensor memory behavior
- stream handshake behavior
- model configuration or parameters

## Numerical debugging

Compare integer values exactly.

Check relevant:

- inputs
- weights
- biases
- accumulator values
- zero points
- scales / requantization parameters
- rounding
- clipping or saturation

Do not replace exact integer verification with floating-point tolerance unless the operation explicitly requires it.

## Structural debugging

For ordering or indexing mismatches, inspect the affected traversal in `control` and its connections in `generator/MemoryHandler.scala` and `generator/BankedReadDispatcher.scala`; use `docs/architecture.md` to locate ownership.

For missing, duplicated, or shifted elements, verify valid/ready behavior and tensor lifetime ownership in `ModelExecutor` before changing memory release behavior.

## Completion

Fix the earliest root cause rather than compensating for it downstream.

Run the focused failing test again.

Then run the relevant model-level verification if the fix affects shared execution behavior.
