# Hardware verification guidance

Use `docs/testing.md` for suite selection and simulator configuration and `docs/verification.md` for reference provenance and exact integer comparison. Confirm named suites exist and tests actually ran; a successful command with no matching tests is not validation.

- Use [`debug-reference-mismatch`](../../.agents/skills/debug-reference-mismatch/SKILL.md) for numerical divergence and [`add-operator`](../../.agents/skills/add-operator/SKILL.md) for verification of a new supported operator. Routine test changes do not require a Vivado skill.
- For memory/address/pipeline changes, select existing focused suites first. `operators.ParameterAddressSpec` covers Conv/Linear parameter reads, singleton and non-power-of-two dimensions, stalls, and restarts; `memory.TensorMemoryTest` covers synchronous responses and clearing. Add cases only for behavior the selected suites do not cover.
- For shared execution changes, include affected generator/controller/memory suites and model verification as described in `docs/testing.md`. Keep model execution at `PARALLELISM=1`; standalone parameter coverage does not establish broader executor support.
- Check accepted-beat ordering, output stability under backpressure, boundary metadata, reset/restart behavior, and cycle/latency expectations when a transformation changes them. Preserve fixed seeds or saved vectors for comparisons and matching numerical precision.
- Model/node tests compare the extracted integer reference; reference generation currently does not compare its ONNX Runtime result. `ModelTopTest` exercises the tensor interface, not `FPGATop`/UART or board execution. State those limits when claiming equivalence or end-to-end correctness.
- Simulation establishes functional behavior for exercised cases. Synthesis mapping and routed timing require their own evidence; do not require FPGA builds for standalone functional checks.
