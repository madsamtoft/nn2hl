---
name: add-operator
description: Add a supported neural-network operator across extraction, Chisel generation and references. Use when implementing a new operator.
---

# Add an operator

Find the existing operator with the closest computation/access pattern. Check only
required integration layers: extraction, model parsing, `NodeSemantics` layouts/
accesses, `NodeBuilder` construction, arithmetic and software references. The
[source map](../../../docs/architecture.md#flow-and-source-boundaries) locates them;
[capabilities section](../../../docs/architecture.md#capabilities-and-grouping) defines stage
composition when needed. Do not change every layer automatically.

Reuse stream interfaces, traversal/`AccessPattern` and `operators/common` arithmetic.
Keep tensor indexing outside arithmetic when existing traversal supplies it.
Preserve valid/ready behavior; do not fix dimensions/P unless inherent to the operation.

Start with focused operator tests, then verify at least one generated-model use
against matching saved reference data. Both are required for completion. Use
[test selection](../../../docs/testing.md#select-tests) for commands and
[provenance](../../../docs/testing.md#provenance-preflight-and-legacy-compatibility)
when preparing/validating model data; do not retrain for an unrelated standalone check.
