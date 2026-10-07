# Testing and Verification

## Overview

Testing is split into three levels:

1. standalone operator tests,
2. node-level verification against software reference data,
3. complete model-level verification.

Prefer the narrowest test that covers the change. Do not run the complete test suite after every modification.

The Makefile is the preferred interface for running tests because it configures model selection, reference generation, verification settings, and other test parameters consistently.

---

## Test Levels

### Operator Tests

Run all standalone operator tests:

```bash
make test-operators