# Development roadmap

This is a prioritized planning list derived from the architecture review. It is
not a requirements specification; use [architecture](../docs/architecture.md),
[testing](../docs/testing.md), and the implementation as the source of truth.


1	Conv parameter addressing	New worst path, −3.449 ns
2	PoolControl address generation	Previously dominant; recheck in functional timing report
3	Requantize → BRAM write pipeline	Multiple previously observed violations
4	Softmax final rounding	Long combinational chain
5	Reset distribution and FC1 MAC


## Priority 0 — correctness and workflow blockers
- [ ] **Improve Vivado workflow robustness and diagnostics.** Streamline the
  Tcl/Makefile synthesis and implementation workflows, ensuring consistent
  configuration, reproducible execution, and clear failure handling. Generate
  and preserve reports for all `ERROR`, `CRITICAL WARNING`, and `WARNING`
  messages, including their sources and context. Ensure diagnostic reports
  are written even when a flow fails prematurely, alongside the relevant logs
  and any available utilization, timing, and constraint reports. Keep reports
  organized by run and stage to support debugging and future comparisons.
- [ ] **Validate and harden activation-memory handling.** Verify ping-pong
  ownership, capacity/length bounds, read-response timing, and final-write
  completion under backpressure; preserve these guarantees in focused memory
  and model-level tests.
- [ ] **Implement actual model parallelism.** Extend traversal, memory,
  scheduling, and operator paths beyond one lane, with exact-output and
  synthesis/resource validation for each supported lane count.

## Priority 1 — trustworthy end-to-end verification

- [ ] **Assert ONNX agreement during reference generation.** Compare the
  quantized ONNX Runtime result with the extracted integer-reference result
  before writing expected vectors. Preserve useful mismatch diagnostics.
- [ ] **Make vectors reproducible and identifiable.** Add an explicit seed,
  use multiple vectors for verification-quality runs, and record model,
  artifact hashes, precision settings, and generator revision in a manifest.
- [ ] **Verify every configured model from preserved artifacts.** Run node and
  model verification for `simple_mnist`, `mnist`, `mlp`, `denoising_cnn`, and
  `gan`, then record whether each failure is elaboration, compilation, or an
  exact-output mismatch.
## Priority 2 — FPGA evidence

- [ ] **Establish a synthesis baseline.** Synthesize `simple_mnist` with the
  supported configuration and retain utilization, RAM-inference, timing, and
  constraint reports.
- [ ] **Verify UART inference on hardware.** Provide a host procedure or tool
  that sends a preserved input vector, receives the output tensor, and compares
  it against the expected vector on a programmed board.

## Priority 3 — planned capability extensions

- [ ] **Support residual graphs before re-enabling `small_resnet`.** Add an
  execution-plan tensor-lifetime strategy and `Add` support, then verify the
  complete model path. This is larger than adding one operator because the
  current executor permits only one live tensor chain.
## Completed or superseded historical items

- **Model verification on Linux and macOS.** The simulator regression and
  `simple_mnist`/`mnist` model verification were validated with
  `PARALLELISM=1` and Verilator 5.044.
- **Unified precision configuration.** `NumericalPrecision` carries the
  requantization and Softmax fractional-bit settings from Make through model
  elaboration and explicitly into both operators; Python reference generation
  consumes the same settings.
- **Supported defaults without hidden overrides.** Model and FPGA workflows
  default to `PARALLELISM=1`; out-of-context Vivado uses `FPGA_CLK`; and the
  documented Make test set matches the five configured models.
- JSON/HEX model loading, memory interfaces, ready/valid checks, and basic
  CI/operator testing are implemented. They remain subject to the regression
  and evidence tasks above.
- The former list's broad entries for randomized testing, FPGA evaluation,
  Requantization rounding, and debug registers are represented by the focused
  verification, FPGA, precision, and observability work above.
