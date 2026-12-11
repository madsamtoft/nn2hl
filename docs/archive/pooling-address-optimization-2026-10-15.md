# MNIST pooling address optimization — 15 October 2026

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Accepted candidate 1 replaces the combinational pooling physical-address expression with a registered address recurrence. Both pooling controllers now meet routed setup timing; whole-design WNS improves by 0.104 ns and TNS improves by 1,731.122 ns. Exact integer outputs and all measured execution cycles are unchanged. The whole design still fails 10 ns timing because FC1's weight-memory-to-accumulator path is now worst.

The starting point is [the Linear/MAC investigation](linear-mac-investigation-2026-10-15.md) and its preserved baseline evidence (`vivado/build/linear_mac_20261015`; historical path). This experiment's evidence directory (`vivado/build/pool_address_20261015`; historical path) preserves the original PoolControl, candidate source/diff/RTL, configuration and file hashes, test logs/JUnit, UART harness, and implementation reports/checkpoints. The baseline directory is unchanged. No training or reference regeneration was performed.

## Confirmed original path

The exact routed startpoint is `network/executor/controller_2/outputY_reg[1]_replica/C` (FDRE); the endpoint is `network/executor/handler/memoryB/ram_reg_0_21/ADDRBWRADDR[9]` (RAMB36E1). The baseline's pool1 timing report (`vivado/build/linear_mac_20261015/current/mnist_int8/board/analysis_route/network_executor_controller_2_out.rpt`; historical path) records −3.012 ns slack, 12.324 ns data delay (7.661 ns logic, 4.663 ns routing), −0.087 ns skew and nine logic levels: two DSP48E1, three CARRY4, LUT2, LUT3 and two LUT6.

The original PoolControl (`vivado/build/pool_address_20261015/baseline/PoolControl.scala`; historical path), lines 24–30, forms:

```scala
x = outputX * strideX + kernelX - padLeft
y = outputY * strideY + kernelY - padTop
address = channel * channelStride + y * inputWidth + x
```

`channel`, `outputY`, `outputX`, `kernelY` and `kernelX` are runtime registers. Shape, strides, padding and physical channel spacing are Scala elaboration constants. For pool1, `strideX=strideY=2`, width 28 and channel stride 784. Multiplication by two simplifies to concatenation; the non-power-of-two address products remain multipliers in emitted RTL. Signed zero extension and `+&` create 22-, 23- and 24-bit intermediate expressions before assignment to the 15-bit request address. There is no division in this PoolControl path.

The mapped Verilog (`vivado/build/linear_mac_20261015/current/mnist_int8/board/analysis_route/mapped.v`; historical path) establishes what both DSPs actually do:

1. `controller_2/_address_T_3`: A receives `{outputY, kernelY}`, B is constant 28, `OPMODE=0000101`. It computes `y*28` and drives PCOUT; AREG/BREG/MREG/PREG are all zero. Its measured A[2]→PCOUT[47] arc is 4.036 ns.
2. `controller_2/_io_request_address_0_T_1`: A is constant 784; B contains the channel state; `OPMODE=0010101` adds the multiplier result to PCIN. BREG=1 absorbs channel state, while AREG/MREG/PREG=0. That register does not interrupt the Y→PCIN→P path. The measured PCIN[47]→P[1] arc is 1.518 ns.

Fabric adds X, masks invalid coordinates and selects the active stage and ping-pong memory before the synchronous RAM address port. These are required address operations in the original implementation, not redundant data MACs. Vivado's default synthesis recognizes multiplier/multiply-add structures, including these constant-coefficient products; operand size and optimization heuristics determine DSP versus fabric mapping. The tool's exact heuristic is not inferred from source alone. See AMD's [Vivado 2026.1 multiplier mapping](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/Multipliers-Implementation), [USE_DSP behavior](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/USE_DSP) and [DSP48E1 ports/registers](https://docs.amd.com/r/2025.1-English/ug953-vivado-7series-libraries/DSP48E1).

This is a shared address cone: the ten recorded pool1 paths start at the same replicated Y register and reach distinct activation-memory address endpoints at −3.012 through −2.877 ns. The top-50 report also contains FC1 memory-to-accumulator paths. Pool2's equivalent source expression maps to fabric, with a separate worst path from `controller_5/channel_reg[0]/C` to `handler/memoryA/ram_reg_0_9/ADDRBWRADDR[12]`: 10.435 ns delay, −1.094 ns slack, eleven logic levels including six CARRY4. Pool1 and pool2 therefore both exercise this generic change, although only pool1 removes DSPs.

## One bounded source change

[PoolControl.scala](../../src/main/scala/control/PoolControl.scala) retains the existing traversal counters, padding comparisons, metadata and start/advance priority. One physical-address register updates on the same accepted advance as those counters. All corrections are calculated once using Scala BigInt and the existing `TraversalMath.addConstant`; no runtime stride calculation or new pipeline stage is introduced.

Let `W` be input width, `K=(kernelHeight−1)*W+kernelWidth−1`, `C=(outputWidth−1)*strideX`, and `R=(outputHeight−1)*strideY*W`.

| Transition | Constant address correction |
| --- | --- |
| Start/reset | Set `−padTop*W−padLeft` |
| Next kernel column | `+1` |
| Next kernel row | `+W−(kernelWidth−1)` |
| Next output column | `+strideX−K` |
| Next output row | `+strideY*W−C−K` |
| Next channel | `+physicalChannelStride−R−C−K` |

The recurrence is the difference between consecutive addresses in the original coordinate formula. Constants and register updates wrap modulo the physical request width, matching the original final truncation. Padding may produce negative intermediate addresses; requests remain disabled and address zero is exposed until coordinates return inside the tensor. Restart/reset initialize the address and all counters together. Completion disables the request on the same edge as before.

The generated-RTL comparison finds only `PoolControl` and `PoolControl_1` changed; the other 47 module bodies are byte-identical. All ports match after source-location comments are removed. Request cadence, memory latency, stage scheduling, activation ownership, ready/valid wiring and MaxPool arithmetic remain in their original modules. No MAC or implementation directive was changed. Reverting the single production source file to `baseline/PoolControl.scala` rejects the hardware candidate independently of its saved evidence.

## Functional and execution evidence

| Verification | Result |
| --- | --- |
| New `controller.PoolAddressSpec` against original source | 6/6 pass, Treadle |
| Candidate focused suites | 24/24 pass across eight suites, Verilator |
| MNIST integer node verification | 16/16 pass; every node cycle count equals baseline |
| Complete MNIST ModelTop | Exact output, 1/1 saved vector; 4,783,479 cycles |
| Saved FPGATop RTL through UART pins | Two transactions without reset; ten exact output bytes each; no fault |
| Compiled test inventory | 33 discovered suites match inventory, including the new regression |

The focused suites are `PoolAddressSpec`, `ReadLayoutSpec`, `MaxPoolTest`, `DirectMemoryReadSpec`, `MemoryHandlerSpec`, `model.MemoryHandlerOperatorsSpec`, `TensorMemoryTest`, and `LayerMemorySpec`. Address traces compare every request and metadata field against an independent coordinate oracle, including disabled padding packets. Cases cover both complete MNIST geometries, overlapping rectangular windows, asymmetric and fully padded windows, strides exceeding kernel dimensions, singleton dimensions, a channel stride equal to capacity, physical gaps, stalls, idle advances, live restart with simultaneous start/advance, reset and consecutive traversals. Memory tests check one-cycle synchronous responses and preservation during stalls/clearing; controller tests include INT8 pooling padding in INT32 storage.

| Measured boundary | Baseline clocks | Candidate clocks | Delta |
| --- | ---: | ---: | ---: |
| Pool1 NodeTop | 68,996 | 68,996 | 0 |
| Pool2 NodeTop | 34,500 | 34,500 | 0 |
| Complete ModelTop tensor transaction | 4,783,479 | 4,783,479 | 0 |
| FPGA final input acceptance → first model output | 4,782,685 | 4,782,685 | 0 |
| UART request/response, each of two transactions | 11,675,403 | 11,675,403 | 0 |

The tensor count includes one setup clock, input transfer and receive loop through the final accepted output. UART uses 868 clocks/bit and the original harness, including its final one-bit guard. The UART serializer applies real output backpressure. These are measured simulation clocks, not board measurements. The complete per-node cycle comparison (`vivado/build/pool_address_20261015/node-cycle-comparison.json`; historical path) records all sixteen nodes.

The same 46 model/parameter/ONNX/reference/vector files match the baseline hashes, including reference manifest SHA-256 `ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7`. References are integer, seed 42, precision 32/24, P=1 and batch 1. No selected expectations changed. The baseline records one final integer-versus-original-ONNX difference of magnitude one; this task preserves integer semantics and does not resolve unrelated numerical approximations. Simulation establishes the exercised cases, not exhaustive formal equivalence or physical-board behavior.

## Comparable routed result

Both runs use Vivado 2026.1 Linux SW build 6511674, IP build 6504888, Artix-7 `xc7a200tfbv484-1`, normal top-level `FPGATop` synthesis, six threads, default `synth_design`, `opt_design`, `place_design`, `phys_opt_design`, and `route_design`. The global `constrs_1` board XDC remains `vivado/constraints/artix7_200t_mini.xdc`, with 10 ns `sys_clk`, unchanged ports/pins and no added exceptions. UART generation remains 100 MHz/115200 baud; verification instrumentation is disabled for the saved FPGA RTL. The only intentional implementation differences are PoolControl's recurrence and the RTL/build evidence directories. All preserved flow/constraint files match the baseline.

Source revision is `c0a7105964f1b88be8332054bfee692f8319b5df`, with the saved candidate diff. Initial hardware/build hashes match the baseline; the baseline's three documented concurrent test-only edits are retained. Candidate `FPGATop.sv` SHA-256 is `88c741bfea88d28de75446527deeb2212868ee5cdf083c0d010b02a29db8ec31`; baseline is `56d1b023afae24189d4236a1acf2c6ee25604d699cb402d57dd9c7faaf480681`. Configuration (`vivado/build/pool_address_20261015/configuration.json`; historical path), identities (`vivado/build/pool_address_20261015/candidate-identities.json`; historical path), commands (`vivado/build/pool_address_20261015/commands.txt`; historical path) and comparison data (`vivado/build/pool_address_20261015/comparison.json`; historical path) accompany the raw reports.

| Routed metric | Baseline | Candidate | Candidate − baseline |
| --- | ---: | ---: | ---: |
| WNS, ns | −3.012 | −2.908 | +0.104 |
| TNS, ns | −2,270.769 | −539.647 | +1,731.122 |
| Setup failing endpoints | 1,494 / 9,141 | 951 / 9,193 | −543 failing |
| WHS, ns | +0.029 | +0.051 | +0.022 |
| THS / hold failures | 0 / 0 | 0 / 0 | 0 |
| Worst pulse-width slack, ns | +4.500 | +4.500 | 0 |
| LUTs | 3,093 | 3,030 | −63 |
| FFs | 1,848 | 1,867 | +19 |
| RAMB36 / RAMB18 | 176 / 6 | 176 / 6 | 0 |
| BRAM tiles | 179 | 179 | 0 |
| DSP48E1 | 13 | 11 | −2 |

Synthesis alone reports LUT/FF/BRAM/DSP of 2,958/1,816/179/13 before and 2,939/1,846/179/11 after. These are separate from the routed measurements above. The tradeoff is address-state FFs for removed live arithmetic; implementation optimization/replication makes the final FF delta smaller than the 30 added source address bits. Both mapped pooling controllers have zero DSPs. The remaining eleven DSPs retain the existing requantization and shared convolution-address functions.

| Routed path | Baseline slack / delay, ns | Candidate slack / delay, ns |
| --- | ---: | ---: |
| Pool1 controller → activation memory | −3.012 / 12.324 | +0.081 / 9.065 |
| Pool2 controller → activation memory | −1.094 / 10.435 | +0.538 / 8.614 |
| FC1 weight memory → accumulator | −2.943 / 12.785 | −2.908 / 12.631 |
| Conv1 weight memory → accumulator | −1.675 / 11.508 | −0.594 / 10.534 |
| Conv2 weight memory → accumulator | −1.271 / 11.163 | −1.473 / 11.207 |
| FC2 weight memory → accumulator | −1.364 / 11.256 | −0.564 / 10.513 |

Paths in this table are each cone's worst reported path, not necessarily the same physical startpoint/endpoint across placement runs. Unchanged compute logic has both improvements and regressions from changed placement/routing; those deltas are not source-level MAC optimizations. The causal structural result is removal of the pooling DSP cascade and constant products from physical-address generation, with positive worst slack for all paths launched by each pooling controller. Only one comparable candidate implementation was run; this is not a multi-run variability study.

The new overall worst path is `network/executor/stage_10/linear/weightMem/data_reg_6_0/CLKARDCLK` → `network/executor/stage_10/linear/mac/accumulator_reg[29]/D`: −2.908 ns slack, 12.631 ns delay (7.072 ns logic, 5.559 ns routing), −0.350 ns skew and sixteen levels (ten CARRY4, LUT3, LUT4, three LUT6 and a RAMB36E1 cascade arc). The top fifty reported setup paths are in this FC1 cone. The routed report (`vivado/build/pool_address_20261015/candidate/board/analysis_route/setup_top50.rpt`; historical path) and per-cone summaries (`vivado/build/pool_address_20261015/candidate/board/analysis_route/path-summary.json`; historical path) preserve the exact endpoints.

Pool1's new worst path is `controller_2/outputY_reg[3]/C` → `handler/memoryB/ram_reg_0_19/ADDRBWRADDR[9]`, through `inside`/request-enable and shared stage/memory selection. It has five LUT levels, no DSP or carry arithmetic, 1.211 ns logic and 7.854 ns routing (86.6% of its delay). Pool2's worst is `controller_5/outputX_reg[2]/C` → the same BRAM address pin: six LUT levels, +0.538 ns slack. These remaining paths are explicitly measured rather than assumed to disappear with multiplication.

The candidate is fully routed: 5,747/5,747 routable nets, zero routing errors, zero hold/pulse-width violations, zero unconstrained internal endpoints, missing clocks or combinational loops. Exported effective XDC, clock interaction, CDC, exceptions, methodology and DRC reports are saved under `candidate/board/analysis_route/` and `reports/`. CDC reports all analyzed paths safely timed; there are no timing exceptions or bus-skew constraints. The original missing I/O-delay treatment for RESET/RX/TX remains, along with RAM output-register/collision and board-configuration warnings. None were waived or changed to improve the comparison. Optional `report_qor_assessment` was unavailable with the installed BASIC license; the failed report attempt is preserved, and the other checkpoint reports completed successfully without that optional feature.

The ordinary build returned failure at its unchanged setup gate after saving `post_route.dcp` and reports, just as the baseline did. No bitstream was produced. This accepts a focused routed optimization; it does not establish 100 MHz closure or signoff of the external interfaces.

## Remaining work and next experiment

The next pooling-only experiment should test eliminating the `inside` comparisons at elaboration **only when all generated windows are proved in bounds**. With zero padding, the supported floor-based output geometry proves this for both MNIST pools. Retain the current comparison path for every geometry requiring padding, and repeat the same address/protocol/cycle and routed checks. This targets the now-observed coordinate→enable→BRAM path without changing pooling semantics or adding cycles. It is a recommendation, not an accumulated candidate change.

Further whole-design WNS improvement is limited by FC1. A separate investigation can isolate its BRAM cascade/bank selection and product/accumulator timing and choose a narrow response or product-register experiment with an explicit cycle budget. The accumulator recurrence still has +7.097 ns slack; it is not the limiting FC1 dependency. Conv1, Conv2 and FC2 remain setup failures as shown above. No MAC changes or compute pipeline redesign were included here.
