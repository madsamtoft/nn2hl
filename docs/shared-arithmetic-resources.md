# Shared arithmetic resources

## Intent

Reduce DSP use by making arithmetic ownership explicit in the execution stage. Conv and Linear are mutually exclusive stage types in the current executor. For P=32, the intended MAC organization is one accumulator/MAC per active lane, shared by Conv and Linear across stages. This preserves lane parallelism while removing duplicate Conv and Linear MACs. Requantization has a separate multiply and can likewise use a shared per-lane arithmetic unit across mutually exclusive requantize nodes. A single unit across all lanes would serialize lane work and is outside this intent.

This is an implementation plan, not a claim that current DSP mappings or timing have been measured. Requantize multiplier widths depend on the fixed-point scale. Synthesis must establish how many DSPs each shared lane unit actually maps to.

## Current ownership

- `operators/Conv.scala` owns a `common.MAC`, its reduction sequencing, bias metadata, and completed-result handling.
- `operators/Linear.scala` owns another `common.MAC` and sequences parameter-read, accumulate, drain, and output states.
- `generator/ParameterFeeders.scala` instantiates those scalar operators for stored P=1 execution.
- `generator/ExecutionStage.scala` builds the active plan's operator chain. `generator/BankedExecutionStage.scala` instantiates an `ExecutionStage` per active lane for banked execution.
- `operators/Requantize.scala` owns an elastic input register, fixed-coefficient multiply, rounding state, and output metadata. `generator/NodeBuilder.scala` constructs a separate instance for each Requantize node in the stream chain.

## Conv and Linear MAC sharing

Move the MAC instance and its accumulator ownership to a common per-lane execution boundary. Conv and Linear should provide the selected activation, weight, `first`, and MAC enable/control to that unit. The active stage selects the consumer and receives the result. Keep one accumulator state per lane because execution is exclusive at that boundary.

Likely files:

- `src/main/scala/operators/common/MAC.scala` defines the arithmetic and accumulator contract. Preserve product width, accumulator width, enable/first behavior and DSP attributes.
- `src/main/scala/operators/Conv.scala` and `Linear.scala` need a shared-MAC interface or a refactoring that removes their private MACs while retaining their distinct stream and reduction control.
- `src/main/scala/generator/ExecutionStage.scala` and `BankedExecutionStage.scala` are candidate ownership/wiring points. Confirm whether sharing belongs in the stage or a scalar operator wrapper so P=1 `StoredConv` and `StoredLinear` continue to work.
- `src/main/scala/generator/ParameterFeeders.scala` adapts stored P=1 operators and must use the same ownership contract.

The result timing must remain aligned with each operator's current control. Conv can consume one tap per clock. Linear's synchronous parameter response and drain cycle are distinct. Preserve valid/ready acceptance, stable stalled output, reset/start behavior, and accumulator initialization at the first reduction item. Do not reset or clear the shared accumulator because an unrelated lane or stage is active.

## Requantize multiplier sharing

Separate the requantize arithmetic core from node-specific configuration. A per-lane unit selects the active node's compile-time multiplier, input/output widths, zero points, and fractional precision, while carrying that configuration with the accepted beat until the product and rounding decision are committed. Retain input and output elastic behavior under backpressure, metadata alignment, exact guard/sticky/tie rounding, output zero point addition, and signed saturation.

Likely files:

- `src/main/scala/operators/Requantize.scala` contains the current multiplier pipeline and exact integer rounding behavior.
- `src/main/scala/generator/NodeBuilder.scala` creates per-node requantizers and is the natural place to pass node configuration into a shared chain-level resource.
- `src/main/scala/generator/ExecutionStage.scala` builds chained stream nodes and currently inserts registered result boundaries according to `resultPipelinePlan`. Sharing must compose with those boundaries and preserve each node's stream order.
- `src/main/scala/generator/BankedExecutionStage.scala` defines the per-lane execution instances for P>1. Verify that sharing is per lane and that inactive lanes remain inactive.

Because scales are model data, keep coefficients in the model-derived node configuration. Do not hardcode model scales or assume all requantize nodes have equal widths or coefficients. If one physical multiply cannot support all configurations without widening, document the supported width and DSP cost from synthesis.

## Verification and evidence

Use exact operator/reference checks for Conv, Linear and Requantize, including first/last reductions, bubbles, stalls, reset/restart, signed extrema, zero points, and rounding ties. Cover P=1 stored execution and banked P=2/4 plus P=32 structural elaboration. Confirm output tensors and cycle behavior against existing expectations.

Run production Scala compilation and focused operator, execution-stage, model/node suites as required by the modified ownership. Then synthesize the same model and parallelism before and after. Record DSP count by hierarchy, LUT/FF changes, timing at the target clock, and routed evidence where available. Simulation and elaboration alone do not establish DSP savings or physical timing.
