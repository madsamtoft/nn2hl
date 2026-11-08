# Hardware tests

Confirm suites exist and ran nonzero cases; consult relevant
[testing](../../docs/testing.md) sections for suite/provenance details as needed.

- Memory/address/pipeline changes need controller/generator/memory checks;
  operator suites alone are insufficient. Reuse
  `operators.ParameterAddressSpec` and `memory.TensorMemoryTest` before adding
  tests for covered cases. Shared execution changes need saved-model P=1/2/4
  checks; retain higher-P regressions without claiming routed support.
- Check accepted ordering, stable stalled output, masks/last, reset/restart and
  cycle expectations. Use preserved vectors/seeds and matching precision.
- Model expectations use `REFERENCE_SOURCE`; nodes remain integer. Preserve the
  directory and manifest. `ModelTopTest` exercises tensors, not UART/board execution.
