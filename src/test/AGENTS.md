# Hardware tests

Use [testing](../../docs/testing.md) for suite selection and strict references.
Confirm selected suites exist and ran nonzero cases.

- Memory/address/pipeline changes need focused controller, generator and memory
  checks; operator suites alone do not cover shared execution. Use existing
  `operators.ParameterAddressSpec` and `memory.TensorMemoryTest` before adding
  tests for already-covered cases. Include saved-model P=1/2/4 checks when shared
  execution changes; retain higher-P regressions without claiming routed support.
- Check accepted ordering, stable stalled output, masks/last, reset/restart and
  cycle expectations. Use preserved vectors/seeds and matching precision.
- Model expectations use `REFERENCE_SOURCE`; nodes remain integer. Preserve the
  selected directory and manifest. `ModelTopTest` exercises tensors, not UART or
  board execution. Simulation does not establish FPGA timing or physical success.
