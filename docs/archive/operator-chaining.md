# Automatic operator chaining

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

The generator now creates memory-to-memory stages from operator capabilities. A memory-backed head supplies traversal and can feed an ordered tail of element-wise operators directly. An element-wise head starts a sequential-only stage. Every operator and quantization transition remains present; no fused operator implementation is introduced. See [architecture](../architecture.md#ping-pong-execution) for the classification and grouping rules.

`SchedulingPlan.group` is a pure, deterministic elaboration function. `StagePlan` checks stream tensor names, shapes, widths and tail capabilities. `StageScheduler` constructs the first operator through the existing traversal/stream builder and folds its remaining nodes through `NodeBuilder.buildStreamNode`. Existing ready/valid connections propagate backpressure without additional arbitration, runtime chain selection or queues. Requantize's two registers and all reduction pipelines remain intact.

The scheduler still runs one stage at a time. Its existing final-write completion controls memory ownership and the next launch. Convolution's write address advances with the final chained stream, independently of upstream pipeline latency. Flatten and Reshape retain standalone stored stages; their reads convert the preceding physical channel layout into contiguous logical order. Shape nodes are not eliminated or appended to a convolution tail.

Only stored tensors determine activation-memory width. For MNIST all stage outputs are INT8 after chaining, while the Conv/Linear accumulators remain INT32 internally. Activation capacity remains 25,088 elements per memory. This changes memory width without changing banking, parameter storage or external interfaces.

Set `-Dnn2hl.chainOperators=false` on sbt to select the original one-operation-per-stored-stage execution. The property reaches forked tests and generators. Tests can also pass `chainOperators = false` directly to the planner/executor.

## Validation configuration

Comparison date: 2026-10-15. The retained closing baseline is `vivado/build/closure_20261015/candidate1_weight_response`, whose FPGA RTL was byte-identical to the initial generated RTL for this work. The ordinary `vivado/build/mnist_int8/...` directory held an older failing build and was not used as the closing baseline.

Both implementations use the same extracted `mnist_int8` model, parameters, saved seed-42 integer reference vector, batch size 1, P=1, requantization/Softmax precision 32/24, FPGATop, 100 MHz clock and 115200 baud. Reference provenance was checked against ONNX, model JSON and parameter hashes. No training, extraction, reference regeneration, constraint or strategy changes were made.

Vivado uses version 2026.1 build 6511674, part `xc7a200tfbv484-1`, the existing `artix7_200t_mini.xdc`, six threads, and the existing default `synth_design`, `opt_design`, `place_design`, `phys_opt_design`, `route_design` sequence. Both comparison flows stop after routing and reports. Functional simulation uses Verilator 5.044; protocol tests enable `nn2hl.verify`. Saved FPGA RTL uses the original `nn2hl.verify=false` setting.

## Measured execution and traffic

| Metric per inference | Stored baseline | Chained |
| --- | ---: | ---: |
| Stages / ownership swaps | 16 | 9 |
| Model cycles | 4,783,617 | 4,708,073 |
| Model time at 100 MHz | 47.83617 ms | 47.08073 ms |
| Stage output writes | 128,990 | 53,460 |
| Accepted traversal reads, including final drain | 4,360,626 | 4,285,096 |
| Enabled RAM reads, including final drain | 4,014,130 | 3,938,600 |
| FPGA/UART request-response cycles | 11,675,541 | 11,599,997 |
| Stored activation width | 32 bits | 8 bits |

The model saves 75,544 cycles (1.58%). Seven removed boundaries account for 75,530 avoided intermediate writes and 75,530 avoided reads: 151,060 avoided transfers. The remaining 14 saved cycles are stage launches/read startup. Convolution and Linear still reread source memory for their reductions; chaining removes materialization of element-wise results. Input loading (784 writes) is excluded from the stage-write column. Read requests include disabled padding requests; enabled reads count only actual RAM accesses. The final ten output reads are included in both read columns.

Model cycles include one initial idle clock, tensor input transfer and execution through the final accepted tensor output, with the existing receive helper's handshake. The FPGA/UART measurement includes 784 request bytes, ten response bytes, 868 clocks per UART bit, and the existing final guard. The identical UART harness measured accepted reads, writes, stage launches and completions on both saved FPGA implementations. Each passed two complete request-response transactions with exact tensor and serialized output bytes.

The nine MNIST stages are:

1. Conv1 → ReLU → Requantize
2. MaxPool1
3. Conv2 → ReLU → Requantize
4. MaxPool2
5. Flatten
6. Explicit activation-format Requantize
7. Linear1 → ReLU → Requantize
8. Linear2 → Requantize
9. Softmax

## Functional checks

All 67 distinct focused cases passed. New stage fixtures use fixed inputs, and model comparisons reuse the saved reference vectors:

| Focus | Cases |
| --- | ---: |
| Deterministic planner, quantization widths, shape/reduction boundaries, invalid adjacency, fallback | 7 |
| Chained execution, shared Conv/Linear/Softmax, spaced channels, stored fallback | 10 |
| Synchronous reads, shared handler, tensor memory | 6 |
| Window/pool/sequential address and layout controllers | 15 |
| Parameter reads, stalls, restart and reset | 11 |
| Ordered quantization transitions and shape boundaries | 4 |
| Divider widths, exact rounding, latency and reset/restart (8,699 quotients) | 4 |
| Softmax configurations | 10 |

The stage tests exercise Conv → ReLU → Requantize, sequential-only Requantize → Requantize → Tanh → ReLU, pooling tails and Linear/Softmax tails. They check input bubbles, sustained transfers, first/middle/final output stalls, output stability, exact intermediate rounding and zero points, pipeline drain, final-write completion, memory ownership, restart, reset while stalled and memory reload. The two-Requantize stream sustains one output per cycle with its original four-register latency.

MNIST passed all sixteen expanded node comparisons and complete-model verification, with one saved integer vector each. After the divider correction, the affected Softmax node and complete model passed again with unchanged cycle counts. `simple_mnist_int8` passed in 163,069 cycles, including a shrinking convolution's spaced channels followed by stored Flatten. The elaboration-property fallback passed full MNIST verification and reproduced 4,783,617 cycles. Baseline, first candidate and final candidate FPGA/UART simulations each passed two exact requests, with assertions enabled in Verilator and accepted-transfer counters agreeing across repeated transactions.

## Timing-path correction

The first chained implementation routed with WNS −0.145 ns, TNS −0.241 ns and two failing setup endpoints. Its worst path ran from `stage_8/softmax/dividers_0/numeratorReg_reg[23]` to `result_reg[6]`: 9.900 ns data delay and 19 logic levels. The dynamic `numeratorReg(bitIndex)` selection fed a mux before the remainder subtraction, rounding comparison and quotient increment. The baseline's worst path had instead been Requantize's integer register to activation memory (9.536 ns, 11 levels).

`DivideRoundEven` now shifts the existing numerator register and consumes its fixed MSB, while shifting the existing quotient register and appending the subtract decision. After each iteration these represent the same consumed numerator prefix and quotient prefix as the indexed implementation. The iteration counter, remainder arithmetic, final rounding, registers and latency are retained. This removes the dynamic bit-selection mux and quotient write decoder without adding a pipeline boundary or changing quantization. The correction is shared by every use of the divider and is justified by the measured failing path; it is not specific to MNIST.

## Synthesis and routed results

| Routed metric | Closing baseline | Chaining only | Final chaining + divider correction |
| --- | ---: | ---: | ---: |
| Clock period | 10 ns | 10 ns | 10 ns |
| Setup WNS | +0.090 ns | −0.145 ns | **+0.664 ns** |
| Setup TNS | 0 ns | −0.241 ns | **0 ns** |
| Setup failing endpoints | 0 | 2 | **0** |
| Hold WHS / THS | +0.051 / 0 ns | +0.048 / 0 ns | +0.031 / 0 ns |
| Pulse width WPWS / TPWS | +4.500 / 0 ns | +4.500 / 0 ns | +4.500 / 0 ns |
| LUTs | 2,433 | 1,734 | **1,698** |
| FFs | 1,688 | 1,342 | **1,342** |
| BRAM tiles | 179 | 131 | **131** |
| DSPs | 19 | 19 | **19** |

Matching normal synthesis reports show 2,404 LUTs / 1,659 FFs for the baseline and 1,732 LUTs / 1,321 FFs for the final candidate, with the same BRAM/DSP counts as their routed results. The activation-memory hierarchy accounts for the 48-tile reduction: two buffers using 64 BRAM tiles become two buffers using 16, with parameter storage unchanged. These are measured mapping results, rather than an assumption that fewer transfers imply fewer memories.

The final worst setup path is `stage_6/requant/roundUpReg_reg` → `handler/memoryA/ram_reg_0_2/DIADI[0]`, through existing requantization rounding/saturation and destination write selection. Its data delay is 9.066 ns with 13 logic levels, versus the first candidate's 9.900 ns divider path with 19 levels. The final clock-path skew is +0.006 ns. The critical path has moved back to the stored output boundary, and the original registered operator boundaries remain intact.

All 4,174 routable nets are fully routed with zero routing errors. Hold and pulse-width failing endpoint counts are zero. `check_timing` reports no unclocked registers, unconstrained internal endpoints or combinational loops. The single `sys_clk` interaction is clean; the CDC report finds no unsafe paths. No timing exceptions or bus-skew constraints are present. Constraints and implementation directives are unchanged.

The original board constraints still omit input delays for RESET/UART1_RX and an output delay for UART1_TX. Methodology retains RAM-output-register/address-collision warnings and those three I/O-delay findings; DRC retains configuration-voltage and DSP-pipelining warnings. The two-buffer scheduling contract prevents simultaneous reads/writes of the same active tensor. These warnings were reviewed without changing attributes, constraints or strategies. The measured result establishes closure of the constrained internal 100 MHz paths; it does not establish complete external I/O timing or board operation. No bitstream or programming was performed.

The first experiment's complete console log is retained despite an initial missing log-directory diagnostic. Updating the second run's shell command file while it was executing caused a shell error after Vivado completed its reports and checkpoints. The command file was corrected, and the final routed checkpoint was reopened in a fresh invocation for independent timing and route validation; its results are retained under `candidate2_divider_shift/board/validation/`.

Commands and raw evidence are retained under `vivado/build/operator_chaining_20261015/`: separate baseline/candidate RTL, configurations, reports/checkpoints, UART harnesses and logs, source snapshots/diff, identities and functional test logs. This directory is ignored build evidence; the results and architectural rules are recorded here for review.

## Changed sources and limits

| Files | Responsibility |
| --- | --- |
| `generator/NodeSemantics.scala` | Central memory-backed, element-wise and layout-boundary classification |
| `generator/SchedulingPlan.scala` | Deterministic stage grouping, validation and storage from materialized layouts |
| `generator/StageScheduler.scala` | Direct operator stream composition; reset and completion span the whole chain |
| `generator/ModelExecutor.scala` | Select chained/fallback planning; retain shared traversal and final-write scheduling |
| `operators/common/DivideRoundEven.scala` | Remove dynamic bit selection on the measured divider critical path, preserving exact results and latency |
| `build.sbt` | Forward the elaboration switch to forked tests and generators |
| `SchedulingPlanSpec`, `SequentialExecutionSpec`, `MemoryHandlerOperatorsSpec`, `StoredConvSpec` | Planning, protocol, arithmetic boundaries, shared memory integration and fallback regressions |
| `docs/architecture.md`, `docs/testing.md`, this document | Contracts, comparison commands and measured evidence |

Flatten/Reshape remain stored boundaries. Memory-backed operators cannot follow another operator within the same stage, and Softmax still needs three memory passes. Existing operator shape/format restrictions, P=1, batch size 1 and single-chain graph constraints remain. Long combinational element-wise tails require model-specific timing validation; the planner is capability-based and does not estimate routed delay. This change establishes exactness for the exercised integer references and simulation cases; it does not establish formal equivalence or physical board execution.
