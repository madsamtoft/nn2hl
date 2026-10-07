---
name: add-operator
description: Add support for a neural-network operator across model extraction, Chisel generation, and verification. Use when implementing a new supported operator.
---

# Add Operator

Start by finding the existing operator with the most similar computation and access pattern.

Determine which layers actually require changes. Do not modify every layer automatically.

## Architecture

Use `docs/architecture.md` for integration points and ownership. Check extraction, model parsing, `NodeSemantics`, `NodeBuilder`, and software references for required support.

Do not add operator-local tensor indexing when an existing `AccessPattern` or traversal can provide it.

Do not duplicate arithmetic already available in `operators/common`.

## Implementation

Reuse existing stream interfaces and preserve valid/ready semantics.

Do not assume fixed tensor dimensions or parallelism unless inherently required by the operator.

Add model/extraction support only when necessary for the operator to reach the hardware generator.

Register hardware construction with `NodeBuilder` and layout/access semantics with `NodeSemantics` where needed.

## Verification

Follow `docs/testing.md`.

Start with focused operator tests.

Then verify the operator against model reference data using an affected model.

A new operator is complete when its standalone behavior and at least one generated-model use are verified.
