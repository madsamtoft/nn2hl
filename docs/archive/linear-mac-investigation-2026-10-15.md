# Linear/MAC FPGA investigation — 15 October 2026

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Fresh board synthesis and routing confirm two problems: the parameter-memory-to-MAC path is too long, and MNIST also has a slower pooling-address path. The accumulator feedback loop itself has more than 7 ns setup slack. No hardware, generator, constraint, or implementation-setting changes were made during this investigation.

## Baseline and evidence identities

Source revision at the start: `676c9ad175d8e226eb758173bb49a4a101d3d409`, initially clean. HEAD advanced concurrently to `c0a7105964f1b88be8332054bfee692f8319b5df`, changing only three unrelated test files (`ConvChannelAddressSpec`, `ConvThroughputSpec`, `FlattenTest`). Final hash checks confirm unchanged hardware, generator/build configuration, selected verification sources, artifacts and reference vectors; those concurrent edits do not change the measured hardware baseline. Their diff is retained separately. Both models use P=1, batch 1, input `[1,1,28,28]`, output `[1,10]`, signed INT8 activations/weights, INT32 bias/accumulation, and fractional precision 32/24. Historical p4/p16 RTL is outside current executor support.

The local evidence directory is vivado/build/linear_mac_20261015 (`vivado/build/linear_mac_20261015`; historical path). It contains:

- `initial-identities.json`: original revision/tree state, reference/vector/artifact hashes, and successful ONNX/JSON/parameter hash checks against the existing reference manifests.
- `source-identities.json`, `current-rtl-identities.json`, and `configuration.json`: source, emitted RTL, BlackBox resource, generation/test flags, timing and measurement configuration.
- `previous/`: copies of pre-investigation RTL, reports/checkpoints, models/parameters, ONNX and reference vectors, preserved before generation.
- `current/<model>/rtl/`, `reference/`, `uart/`, and `board/`: the new FPGA RTL, saved references, direct UART simulation harness/results, and fresh synthesis/place/route checkpoints and reports. `board/analysis_route/` includes detailed paths, mapped Verilog, primitive properties, effective XDC, route status, CDC, methodology and exception reports.
- Generation, functional-test, build and checkpoint-inspection logs; `verification-results.json` and `measurement-summary.json` summarize results without replacing the original reports.

| Model | FPGA `FPGATop.sv` SHA-256 | Existing `reference.json` SHA-256 |
| --- | --- | --- |
| `simple_mnist_int8` | `e49937ec412e98e36a3f171096e4303fab540bb0163098da0c6b6d94621ecdf8` | `1f268c7f87fde3c5325056b5464427927ba477058b58360c8f73830e5d5bf494` |
| `mnist_int8` | `56d1b023afae24189d4236a1acf2c6ee25604d699cb402d57dd9c7faaf480681` | `ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7` |

Each reference manifest's model JSON, ONNX and every listed parameter hash matched the files used. The simple reference is unseeded; its actual input HEX files were preserved. MNIST's manifest specifies seed 42. Both use integer expectations and record ONNX Runtime 1.29.0 with `ORT_DISABLE_ALL`. References were reused, with no training or reference regeneration.

Generation used the existing `make compile-model MODEL=<simple_mnist|mnist> PARALLELISM=1`: `FPGATop`, 100,000,000 Hz, 115,200 baud, verification instrumentation disabled. Board runs used:

```bash
make -f vivado/Makefile build QUANT_MODEL=simple_mnist_int8 PARALLELISM=1 FPGA_BUILD_ROOT=vivado/build/linear_mac_20261015/current/simple_mnist_int8
make -f vivado/Makefile build QUANT_MODEL=mnist_int8 PARALLELISM=1 FPGA_BUILD_ROOT=vivado/build/linear_mac_20261015/current/mnist_int8
```

Actual tool: Vivado 2026.1 Linux, SW build 6511674, IP build 6504888, through the established macOS Docker wrapper. Target: `xc7a200tfbv484-1`, speed file production 1.23. Normal top-level synthesis; six threads; `synth_design`, `opt_design`, `place_design`, `phys_opt_design`, `route_design`, with their existing default directives. No OOC estimates are presented as routed results.

The sole board XDC, loaded globally through `constrs_1`, was `vivado/constraints/artix7_200t_mini.xdc`: 10 ns `sys_clk`, FPGA clock W19, RESET Y19, RX W17, TX V17, LVCMOS33. There was no `vivado/local.mk` override. The original constraint source is saved under `configuration/constraints/`; each checkpoint's exported effective XDC is retained as well. Clock/baud generation and board clock agree.

Pre-existing FPGA RTL differs from the current emitted RTL, including requantization implementation/constants. Historical builds lack a matching source/configuration manifest. They are retained for provenance but no historical timing/resource delta is attributed to current source changes.

## Functional correctness and execution measurements

Verilator 5.044, sbt 1.12.15, Java 17.0.18, Apple Clang 21.0.0. Model/node tests used `VERIFY=true`, integer references, one saved synthetic vector per model/node, P=1 and precision 32/24.

| Check | Result |
| --- | --- |
| Complete `ModelTop`, simple MNIST | Exact integer output, 1/1 test, 173,891 cycles |
| Complete `ModelTop`, MNIST | Exact integer output, 1/1 test, 4,783,479 cycles |
| Model nodes | Simple 6/6; all 16 MNIST nodes pass across the original run and isolated retry |
| `MACTest`, `LinearTest`, `ParameterAddressSpec` | 24/24 tests; signed arithmetic/bias wrapping, singleton and non-power-of-two dimensions, stalls and restarts |
| Actual emitted `FPGATop` RTL through UART pins | Both models: two transactions without reset, ten exact expected output bytes per transaction, no bridge fault |

The initial MNIST node run passed 15 nodes and failed to link the simulator for `/conv1/Conv/Requantize`: missing Verilator archive and undefined C++ symbols, before numerical simulation. The isolated test retry passed at 25,091 cycles. Its original failure log is retained; the underlying build failure was not established as a hardware issue.

`ModelTopTest` elaborates separate simulation RTL with verification instrumentation; it does not consume saved FPGA RTL. To validate the precise FPGA artifact, the investigation additionally compiled each saved `FPGATop.sv` and `ParameterMemory.v` with a standalone SystemVerilog UART harness using `--binary --timing --assert`. Harnesses, compile/run logs and binaries are retained in `current/<model>/uart/`. They checked internal accepted model outputs and external UART bytes, framing, transaction restart and bridge fault status. The UART serializer imposed real output backpressure.

| Measured boundary | Simple MNIST clocks | MNIST clocks |
| --- | ---: | ---: |
| Tensor-interface transaction, existing test | 173,891 | 4,783,479 |
| Final tensor input acceptance to first model output, FPGA UART simulation | 173,097 | 4,782,685 |
| Complete UART request/response, each of two transactions | 7,065,815 | 11,675,403 |

The tensor-test count includes one setup clock, input transfers and the receive loop through the final output. The UART count runs from before the first request-byte start through the final response stop-bit sample plus an 868-clock guard; it includes 784 input bytes, model work, output stalls, ten response bytes and harness inter-byte scheduling. UART uses 868 clocks/bit. The watchdog was 50 million clocks, not a measured execution time.

At a nominal 100 MHz these UART counts correspond to 70.65815 ms and 116.75403 ms. These are simulation schedule conversions, not verified board performance: neither routed design meets 100 MHz. UART transport dominates simple MNIST, so improved core timing need not materially improve host-observed inference time.

The existing manifests record zero integer-versus-original-ONNX differences for the simple vector, and one differing output of magnitude one for the MNIST vector. Hardware matches the selected integer expectations exactly; MNIST is not established as exactly equivalent to original ONNX. Repeating a saved vector establishes the exercised arithmetic/protocol behavior, not exhaustive input coverage or classification accuracy. No physical-board or post-route-netlist numerical simulation was performed.

## Fresh synthesis and routed baseline

| Model / stage | LUT | FF | RAMB36 | RAMB18 | BRAM tiles | DSP48E1 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Simple / synthesis | 1,218 | 811 | 32 | 3 | 33.5 | 4 |
| Simple / routed | 1,224 | 820 | 32 | 3 | 33.5 | 4 |
| MNIST / synthesis | 2,958 | 1,816 | 176 | 6 | 179 | 13 |
| MNIST / routed | 3,093 | 1,848 | 176 | 6 | 179 | 13 |

| Routed model | WNS ns | TNS ns | Setup failing endpoints | WHS ns | Hold failing endpoints | Worst pulse-width slack ns |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Simple | −0.595 | −7.652 | 28 / 2,983 | +0.096 | 0 | +4.500 |
| MNIST | −3.012 | −2,270.769 | 1,494 / 9,141 | +0.029 | 0 | +4.500 |

Both are fully routed: 2,426/2,426 and 5,911/5,911 routable nets, zero routing errors. Both established builds returned failure at the setup-timing gate, after saving `post_route.dcp` and reports. The gate stayed enabled and prevented bitstream generation. This is a completed failing routed baseline, not an interrupted implementation run.

Constraint coverage prevents a full closure claim even apart from negative setup slack: RESET and UART RX have no input-delay/explicit asynchronous exception treatment, and UART TX has no output delay. There are no unconstrained internal endpoints, missing clocks or combinational loops. CDC reports say all analyzed paths are safely timed, but that does not establish asynchronous-pin coverage when those ports lack a documented constraint treatment. There are no bus-skew constraints in the active XDC.

Methodology reports contain RAM output-register warnings (26 simple, 132 MNIST), address-collision warnings (16/64), three missing-I/O-delay warnings each, and large-setup-violation warnings for MNIST. DRC also reports missing CFGBVS/CONFIG_VOLTAGE and DSP MREG/PREG recommendations. The ping-pong ownership contract helps explain collision warnings but they were not suppressed. External-interface assumptions and board configuration require explicit review before signoff; no exceptions or board voltages were guessed. The baseline uses the flow's zero-slack acceptance gate, with no additional positive margin.

## Actual critical paths and source attribution

Detailed reports are under `current/<model>/board/analysis_route/`. Delay is routed data-path delay, distinct from slack, which also includes clock skew, uncertainty and setup requirements.

| Model / path | Delay ns | Slack ns | Logic levels |
| --- | ---: | ---: | --- |
| Simple Linear weight BRAM → accumulator | 10.546 | −0.595 | 14: 8 CARRY4, 2 LUT3, 3 LUT6, RAMB36 cascade arc |
| Simple Conv weight BRAM → accumulator | 10.201 | −0.299 | 15 |
| MNIST pool1 controller → activation BRAM address | 12.324 | −3.012 | 9: 2 DSP48E1, 3 CARRY4, LUT2, LUT3, 2 LUT6 |
| MNIST FC1 weight BRAM → accumulator | 12.785 | −2.943 | 16 |
| MNIST Conv1 weight BRAM → accumulator | 11.508 | −1.675 | 14 |
| MNIST FC2 weight BRAM → accumulator | 11.256 | −1.364 | 14 |
| MNIST Conv2 weight BRAM → accumulator | 11.163 | −1.271 | 15 |
| MNIST pool2 controller → activation BRAM address | 10.435 | −1.094 | 11 |

Simple's worst path starts at `network/executor/stage_4/linear/weightMem/data_reg_0_0/CLKARDCLK` and ends at `network/executor/stage_4/linear/mac/accumulator_reg[29]/D`. It contains 6.985 ns logic and 3.561 ns routing, with −0.075 ns clock skew. The BRAM clock-to-cascade arc is 2.872 ns, followed by a 0.425 ns cascade-input-to-data arc; bank/cascade output then feeds fabric multiplication and accumulation. Parameter address generation is not on this path.

Trace to [ParameterMemory.v](../../src/main/resources/ParameterMemory.v), enabled synchronous read; [Linear.scala](../../src/main/scala/operators/Linear.scala), `weightRead`/`mac.io.yInput` and accumulate state; [MAC.scala](../../src/main/scala/operators/common/MAC.scala), lines 18–25, multiplication, sign extension and accumulator update. FIRRTL/emitted RTL source locators confirm a signed 8×8→16 product, sign-extended to 32 before addition. Synthesized `product__*carry*` cells appear partly beneath `weightMem` after cross-boundary optimization; that hierarchy name does not mean the source ROM computes products.

MNIST's worst path starts at `network/executor/controller_2/outputY_reg[1]_replica/C` and ends at `network/executor/handler/memoryB/ram_reg_0_21/ADDRBWRADDR[9]`. Logic is 7.661 ns, routing 4.663 ns, skew −0.087 ns. It traverses `_address_T_3/PCOUT` and `_io_request_address_0_T_1/P`: the DSP arcs alone contribute 4.036 + 1.518 ns, followed by fabric addition, stage/memory selection and BRAM address setup.

Trace to [PoolControl.scala](../../src/main/scala/control/PoolControl.scala), lines 24–30: coordinate formation and `channel * readStride + y * width + x`; [ModelExecutor.scala](../../src/main/scala/generator/ModelExecutor.scala), stage-controller selection; [MemoryHandler.scala](../../src/main/scala/generator/MemoryHandler.scala), shared memory request routing; [TensorMemory.scala](../../src/main/scala/memory/TensorMemory.scala), synchronous read address. Emitted pool1 arithmetic uses constant channel stride 784 and row width 28, with 22/23/24-bit intermediate address expressions before the 15-bit request. This is elaborated constant-coefficient address arithmetic, not a model-data MAC.

### Accumulator recurrence is not the limiting dependency

| Feedback register → same accumulator | Delay ns | Slack ns |
| --- | ---: | ---: |
| Simple Linear | 2.826 | +7.163 |
| Simple Conv | 2.877 | +7.068 |
| MNIST FC1 | 2.823 | +7.183 |
| MNIST FC2 | 2.877 | +7.179 |
| MNIST Conv1 / Conv2 | 2.876 / 2.876 | +7.180 / +7.179 |

The recurrence is a 32-bit carry-chain addition with control, not a multiply in the feedback loop. The adder contributes to the long parameter/product arrival path, but pipelining the feedback recurrence or adding interleaved partial sums would target a path that already has ample margin.

## Observed primitive mapping and pipeline contract

All Linear and Conv MAC instances use **zero DSP48E1s** in both synthesis and routed hierarchy reports. Multiplication, accumulation and bias/output addition use LUTs and CARRY4; accumulator storage uses FDREs. Mapped Verilog shows the separate 32-bit bias add as eight CARRY4s. MAC multiplication is not accidentally widened to 32×32. The 8-bit signed operands and 32-bit accumulator fit a DSP48E1's 25×18 multiplier and 48-bit arithmetic capacity; widths do not inherently preclude a single-slice implementation. See AMD's [7-series primitive specification](https://docs.amd.com/r/2025.1-English/ug953-vivado-7series-libraries/DSP48E1).

| Routed block | MAC LUT / FF / DSP reported in hierarchy | Weight storage | Bias storage |
| --- | --- | --- | --- |
| Simple FC, 5408→10 | 87 / 32 / 0 | 16 RAMB36 + bank logic | 1 RAMB18 |
| MNIST FC1, 3136→128 | 61 / 42 / 0 | 104 RAMB36 + bank logic | 1 RAMB18 |
| MNIST FC2, 128→10 | 61 / 32 / 0 | 1 RAMB18 + logic | 1 RAMB18 |

These hierarchy counts include optimization/replication effects and exclude some multiplier logic moved across module boundaries; they are not isolated arithmetic-area measurements. Activation ping-pong memories consume 16 RAMB36s in simple MNIST and 64 in MNIST. Total BRAM occupancy is 9.18% and 49.04%, while LUT/DSP occupancy is low. Deep FC1 coefficient storage is a substantial physical resource, regardless of the small scalar MAC count.

Simple's four DSPs are two per Requantize stage. MNIST's thirteen are ten in five Requantize stages, two in pool1 address arithmetic, and one in shared convolution output addressing. All observed DSPs have `MREG=0`, `PREG=0`; input-register usage varies. In particular, pool1's first DSP has AREG/BREG=0/0 and the second 0/1: the failing Y-coordinate path crosses the combinational DSP cascade without a pipeline boundary. DSP presence alone therefore does not imply good timing.

Every inspected weight-memory primitive has `DOA_REG=0`, `DOB_REG=0` (17 primitives simple, 114 MNIST). The ROM still has synchronous one-cycle reads; the optional additional BRAM output pipeline register is absent. ROM cascade/bank-selection delay and multiplication/accumulation share the response cycle.

Linear accepts and registers activation/metadata while launching parameter reads, accumulates the response on the next clock, then accepts another feature or waits for its output handshake. Its best input initiation interval is two clocks. There is no weight-response or product register separating these operations. Bias is captured on the first response and added after accumulation. Conv uses the same MAC but can accept one tap per clock; it also handles stalled parameter responses and result metadata. A shared MAC latency change cannot be applied safely to Conv without updating that pipeline.

There is no evidence that extra source module boundaries are causing this delay. The confirmed excess combinational span is memory response/cascade → multiplication → accumulation. Requantization is separated from Linear by complete-tensor storage, so it is not another arithmetic stage in the failing Linear path.

## Prioritized opportunities and minimal implementation strategy

The following are proposals, not implemented optimizations or measured gains. AMD documents inference preferences through [USE_DSP, Vivado 2026.1](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/USE_DSP); neither a preference nor an added register guarantees fusion, closure or faster inference.

| Priority / option | Expected timing and resources | Execution/interface implications | Correctness and verification risk |
| --- | --- | --- | --- |
| First MAC experiment: canonical feedback-select expression, then a separate narrowly scoped DSP preference if needed | Express `(first ? 0 : accumulator) + signedProduct`, retaining enable/reset and explicit widths. Could enable one fused DSP per MAC and reduce LUT/carry use; PREG absorption could reduce fabric FFs. BRAM unchanged. Small 8×8 synthesis heuristics and first/control muxes have not been isolated as causes, so mapping and timing remain uncertain. | No added cycles, no memory-latency or handshake change. Assess both Linear and Conv because they share MAC. | Algebraically identical modulo 2^32, including first/enable/reset, if sizing is preserved. Keep this experiment separate from pipelining so its effect is attributable. Run focused MAC, Linear, Conv and model tests; inspect actual DSP control/PREG mapping and route both models. |
| First MNIST architectural target: generic registered pooling-address recurrence | Replace live constant products/additions with registered physical addresses and constant updates on accepted traversal advances, following existing traversal patterns. Expected removal of the two pool1 DSPs; extra address FFs and constant-adder/control LUTs, BRAM unchanged. Shortens the actual worst dependency and may also help pool2. | Aim for unchanged request cadence, start/advance semantics and one-cycle RAM interface. No extra memory pipeline. A recurrence must support arbitrary supported shapes, strides, padding and channel spacing. | Address arithmetic only, no quantization change. Check complete accepted-address traces, first/end/last, padding, stalls, restart and bounds; generator/memory and MNIST regressions. This is a separate source change in PoolControl, not a model-specific MAC workaround. |
| Next Linear candidate: opt-in product register with delayed commit | Split ROM/multiply from the 32-bit add. Approximately 16 product FFs plus pending/first metadata per Linear in fabric, or DSP MREG if inferred; LUT/DSP effects depend on mapping, BRAM unchanged. Deep FC1 ROM/product delay may still exceed the target. | Preserve II=2 by committing the prior product while accepting the next operand on the existing alternate clock. Delay final output until commit; expected +1 cycle/output group if overlapped correctly: +10 simple, +138 MNIST across both FCs, before integration effects. A naive extra state per feature would instead cost tens/hundreds of thousands of clocks. Keep Conv's current latency unchanged. | Align first, enable, lane validity and completion; flush pending work on reset. Test singleton groups, back-to-back groups/tensors, stalls and final output stability. Preserve signed 16-bit product and modulo-32 accumulation/bias semantics. |
| Alternative: registered weight response / matched operands | Break BRAM/cascade/bank selection from the multiply-plus-add stage. Around eight weight bits plus activation/metadata/control storage, possibly absorbed into BRAM/DSP input registers; no coefficient-capacity saving. A ROM-bank mux may remain outside internal BRAM registers. | Adds response latency; requires explicit pending/hold semantics and operand alignment. Maintaining II=2 needs overlapping scheduling. More interface reach than a product register. For Conv, maintaining II=1 requires a proper elastic pipeline. | Disabled-read behavior, stalled responses and bias timing are central. Run parameter-address and memory-response checks before integration. No arithmetic change is needed. |
| Defer: recurrence pipelining/interleaving, output-only register, bias folding, narrowing, cross-stage MAC sharing | Feedback already has >7 ns slack; output-only registers miss the failing input path. Narrowing is unnecessary for DSP fit. Sharing saves arithmetic only with new parameter selection/arbitration; it does not remove the measured dependency. | Recurrence interleaving needs multiple sums/drain handling; bias folding changes first-group logic; sharing changes scheduling. Broad pipeline/directive searches obscure causality. | Higher transaction/overflow/ownership risk without a demonstrated bottleneck benefit. Model-specific width or coefficient assumptions would violate reusable-generator goals. |

The smallest justified MAC patch to try first is the cycle-preserving expression/mapping experiment in `operators/common/MAC.scala`, with its own before/after synthesis and route results. A DSP-only result is insufficient: check whether multiplication **and** accumulation were fused, where first/enable/reset muxes landed, and which physical registers were used. Keep bias addition, all widths, tensor ownership and memory behavior unchanged.

If that fails to shorten the parameter-to-accumulator path enough, the next bounded implementation is a Linear-only optional product stage in MAC plus explicit pending-commit handling in `Linear.scala`. Do not silently change Conv's shared-helper latency. A parameter-response register is an alternative if deep FC1 memory delay dominates the new product stage. No specific timing gain is established without rebuilding.

Whole-design closure also requires attention to pooling and Conv: simple Conv already fails by 0.299 ns; MNIST has failures in both pooling controllers, both Linear stages and both Conv stages. A Linear-only improvement cannot be claimed as 100 MHz closure for either current design. Address the MNIST pooling recurrence independently, then reassess all critical paths after each measured change.

## Required regression and measurement plan

1. Freeze and reuse the saved manifests/vectors, ONNX/JSON/parameter hashes, precision, generator flags, 100 MHz/baud pairing, target, complete constraints/order/scope, tool versions and flow settings. Record the candidate revision/diff and regenerated RTL/BlackBox/init-file identities in a separate evidence directory. Resolve external I/O/board constraints as a separately identified comparison difference, not a hidden optimization.
2. For a MAC-expression change, run `operators.common.MACTest`, `operators.LinearTest`, `operators.ConvTest`, and `operators.ParameterAddressSpec`. For a pipeline implementation, add meaningful cases for pending-commit reset/flush, enable bubbles, first/last overlap, signed extrema, modulo overflow and stalled final results; prove expected latency and accepted-packet cadence. Existing random tests alone do not establish every overflow/pipeline corner.
3. For pooling/address or memory-interface changes, include `operators.MaxPoolTest`, `generator.DirectMemoryReadSpec`, `generator.MemoryHandlerSpec`, `generator.MemoryHandlerOperatorsSpec`, and `memory.TensorMemoryTest`, plus address-trace equivalence for supported pool geometries and stalls. Keep scheduling, storage ownership and padding behavior intact.
4. Run both models' complete node and ModelTop verification against the same saved integer vectors. Preserve the original ONNX difference explicitly. Regenerate FPGA RTL with verification instrumentation disabled and repeat exact UART pin-level tests, consecutive transactions, framing/fault checks, and backpressure checks. Add independent fixed-seed vectors for broader coverage without replacing the baseline vector identities.
5. Rebuild both established board flows into new directories; preserve synthesis/place/route checkpoints, all logs and warnings. Compare LUT/FF/RAMB18/RAMB36/DSP counts, actual DSP A/B/M/P registers, BRAM output-register properties, WNS/TNS/failing endpoints, WHS/THS, pulse width, routed status, methodology/DRC/CDC/exception coverage and the worst paths per MAC/controller. Inspect the newly limiting path, not only the original endpoint.
6. Compare measured tensor cycles, feature initiation interval, output-group overhead and UART transaction cycles. Evaluate latency as cycles divided by a clock supported by routed timing with an explicitly chosen positive margin. Keep UART divisors matched if frequency changes. Accept a candidate on exact arithmetic/protocol behavior and measured whole-design timing/performance; reject a resource or WNS improvement that regresses the required execution performance.

No speculative optimization was implemented. The evidence supports a small cycle-preserving MAC mapping experiment, with Linear-local pipelining as a conditional next step, and a separate pooling-address change for MNIST's current worst path.
