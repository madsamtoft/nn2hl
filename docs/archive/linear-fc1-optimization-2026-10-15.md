# Linear/FC1 timing optimization — 15 October 2026

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Accepted candidate 2 improves MNIST routed WNS from −2.908 ns to −0.551 ns and TNS from −539.647 ns to −8.485 ns, with exact integer outputs and all measured cycles unchanged. It adds only synthesis preferences to the original MAC arithmetic. Candidate 1 produced no improvement and was reverted. The design still fails 10 ns setup timing.

This investigation starts from the [accepted pooling-optimized MNIST implementation](pooling-address-optimization-2026-10-15.md). The evidence is preserved under vivado/build/fc1_mac_20261015 (`vivado/build/fc1_mac_20261015`; historical path), with separate directories for each candidate. The original pooling baseline remains unchanged.

## Actual baseline path and source

The worst routed path starts at `network/executor/stage_10/linear/weightMem/data_reg_6_0/CLKARDCLK` (RAMB36E1) and ends at `network/executor/stage_10/linear/mac/accumulator_reg[29]/D` (FDRE). It has −2.908 ns slack and 12.631 ns delay: 7.072 ns logic, 5.559 ns routing, −0.350 ns skew, sixteen logic levels comprising ten CARRY4, LUT3, LUT4, three LUT6 and a RAMB36E1 cascade arc. The exact baseline path report (`vivado/build/pool_address_20261015/candidate/board/analysis_route/network_executor_stage_10_linear_mac_into_accumulator.rpt`; historical path), mapped Verilog and primitive properties are retained.

The path crosses a 2.872 ns BRAM clock-to-CASCADEOUTA arc, a 0.425 ns CASCADEINA-to-DOADO arc in `data_reg_7_0`, and 2.441 ns routing to multiplier/bank-selection fabric. Some product LUTs have moved under `weightMem` during optimization; the source ROM does not perform multiplication.

Source chain:

1. [ParameterMemory.v](../../src/main/resources/ParameterMemory.v) implements an enabled synchronous read, holding `data` when disabled. [ParameterMemory.scala](../../src/main/scala/memory/ParameterMemory.scala) binds its width, depth and initialization file.
2. [Linear.scala](../../src/main/scala/operators/Linear.scala) launches weight/bias reads when it accepts an input and captures activation/metadata into `operands`. `weightRead` supplies `mac.io.yInput` through the lane-valid zero mux; `operands.data(0)` supplies `mac.io.xInput`.
3. [MAC.scala](../../src/main/scala/operators/common/MAC.scala) forms a signed product and updates its enabled, synchronously reset accumulator. The first product replaces the previous sum; later products accumulate. Bias is added separately after the MAC.

Both multiplication operands are runtime signed INT8 values. A selected coefficient from a model-specific ROM is not a single elaboration-time multiplier constant. The product is signed 16-bit, then sign-extended to the signed 32-bit accumulator. Addition wraps modulo 2³²; no saturation, rounding, bias folding or accumulator narrowing is involved. FC1 has 3,136 inputs and 128 outputs, so its weight ROM has 401,408 eight-bit entries. Its weight storage uses 104 RAMB36s, with separate bias storage.

Parameter reads take one clock, with `DOA_REG=DOB_REG=0`: the synchronous RAM read exists, but its optional additional output register is absent. Linear accepts activation and launches the read at E0, consumes the response and updates the accumulator at E1, and can accept the next feature at E2. Its best feature initiation interval is two clocks. The multiplier has no output register; multiplication and addition share the response-to-accumulator cycle. All four baseline Conv/Linear MACs use LUT/carry arithmetic and zero DSPs. The accumulator feedback path itself has +7.097 ns slack, so feedback pipelining is not the first target.

## Minimal alternatives evaluated

| Option | Expected implementation and cost | Cycle/interface implications |
| --- | --- | --- |
| Select zero/accumulator before adding the product | Could simplify the first-product select or expose a MAC pattern; no added source registers | Same latency, cadence and handshakes; tested as candidate 1 |
| Scoped DSP preference on product/accumulator | INT8×INT8 and INT32 accumulation fit one DSP48E1 per MAC; potentially fewer fabric LUTs/FFs, up to four additional DSPs, unchanged BRAM | Existing operand and accumulator registers may be absorbed without adding a stage; tested as candidate 2 |
| Registered product | Approximately 16 product FFs plus pending/first metadata per Linear, or DSP MREG if inferred; isolates accumulation from memory/multiplication | Commit on the existing alternate read clock to preserve II=2; final drain expected to add one clock/output, about 138 clocks for MNIST's two Linear stages; not implemented |
| Registered weight response with matched activation/metadata | Eight weight bits plus any alignment/pending state; can reuse held operand state if overlap is proved; BRAM output/DSP input register absorption must be checked | Separates RAM cascade/bank selection from multiply/add; requires explicit response alignment and final drain; not implemented |
| Remove Linear's lane-valid weight-zero mux | MAC enable already excludes invalid lanes; could remove input gating, although synthesis may already do so | No intended cycle change; separate possible experiment |

A DSP48E1 provides a signed 25×18 multiplier and a 48-bit arithmetic unit, so the original widths do not require multiple DSPs. Its pre-adder has no matching operation in this MAC. A/B registers may absorb existing accepted-operand state, and PREG may absorb the existing accumulator. Adding MREG or another register cannot be treated as a free timing fix: it changes response/commit alignment and needs explicit scheduling. DSP mapping and register absorption are measured below, not assumed. AMD documents [MAC/register absorption](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/Multiply-Add-and-Multiply-Accumulate-Implementation), [multiplier mapping choices](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/Multipliers-Implementation), and [DSP48E1 ports/registers](https://docs.amd.com/r/2025.1-English/ug953-vivado-7series-libraries/DSP48E1).

## Controlled experiments

**Candidate 1 — feedback-select expression: rejected and reverted.** Change only `first ? product : accumulator + product` to `(first ? 0 : accumulator) + product`, preserving enable/reset and all widths. It passed 34 focused tests, all sixteen MNIST nodes, the complete model and two UART transactions with identical cycles. All twenty parameter-interface trace fingerprints matched the original MAC implementation.

Synthesis kept the same fabric implementation. Routed resources and the complete timing summary exactly matched the pooling baseline: WNS −2.908 ns, TNS −539.647 ns, 3,030 LUTs, 1,867 FFs, 179 BRAM tiles, eleven DSPs. The exact FC1 path and delay remained unchanged; placement and post-route physical-design checksums also matched. The experiment does not support retaining this source rewrite. Its source, hypothesis, logs, RTL, reports and checkpoints remain under candidate1_feedback (`vivado/build/fc1_mac_20261015/candidate1_feedback`; historical path).

**Candidate 2 — DSP preference: implementation and validation.** Restore and byte-compare the original MAC source first, then add only `use_dsp = "yes"` synthesis attributes to the product and accumulator. The change applies to the shared MAC used by two Conv and two Linear stages. Source arithmetic, widths, reset/enable, bias addition, scheduling and IO remain unchanged. Native functional tests also exercise Conv because it uses that same helper.

An initial module-target attribute passed standalone/node tests but caused a FIRRTL 1.6.0 `DedupAnnotationsTransform` MatchError during full-model elaboration, before simulation. That failed source and logs are preserved in `candidate2_dsp/annotation-module-attempt/`. Attaching the same preference to the arithmetic signals' ReferenceTargets passed full FPGA-top elaboration. All focused, node and complete-model tests were repeated for the corrected implementation. No compiler upgrade, deduplication disable, timing exception or arithmetic workaround was added.

Candidate 2 is retained on the routed and functional evidence below. Its original arithmetic was not restructured, and no source pipeline registers were added.

## Reproducibility and verification boundaries

Both candidates use the same saved integer vectors and manifest, seed 42, one vector per node/model, batch 1, P=1, precision 32/24 and unchanged ONNX/JSON/parameter hashes. The MNIST reference manifest SHA-256 remains `ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7`. No training, extraction, reference regeneration or expectation changes were performed. The existing one-unit integer-versus-original-ONNX difference remains outside this task.

The focused suites are `operators.common.MACTest`, `operators.LinearTest`, `operators.ConvTest`, `operators.ParameterAddressSpec`, `generator.DirectMemoryReadSpec`, `generator.MemoryHandlerSpec`, `model.MemoryHandlerOperatorsSpec` and `model.SequentialExecutionSpec`. The strengthened MAC regression covers signed extremes, modular overflow at 16 and 32 bits, first/enable interaction, disabled bubbles and reset priority. It passed seven tests against the unchanged MAC before either candidate. Parameter tests compare every cycle, including synchronous read addresses/enables, ready/valid behavior, first/final boundaries, stalls and three consecutive tensors; all twenty saved trace fingerprints must match.

Board comparisons use the same Vivado 2026.1 Linux SW build 6511674/IP build 6504888, `xc7a200tfbv484-1`, global board XDC, 10 ns `sys_clk`, 100 MHz/115200 baud FPGA generation and default six-thread synthesis/opt/place/phys-opt/route sequence. Verification instrumentation is disabled in the saved FPGA RTL. Reports, checkpoints, constraints, BlackBox sources, exact commands, source diffs and SHA-256 identities are preserved separately. Only the MAC source and evidence paths differ intentionally.

The initial revision was `c0a7105964f1b88be8332054bfee692f8319b5df` with the accepted pooling changes already in the working tree. During candidate 1, HEAD advanced to `5edbdfead5eed9fb2bde5bc7ecf750494528c1af`, committing those same three pooling files. Their content and all baseline identities remained unchanged; the concurrent commit diff is preserved. This changes revision bookkeeping, not the measured baseline hardware.

## Routed comparison and remaining path

| Routed metric | Pooling baseline | Candidate 1, rejected | Candidate 2, retained |
| --- | ---: | ---: | ---: |
| WNS, ns | −2.908 | −2.908 | −0.551 |
| TNS, ns | −539.647 | −539.647 | −8.485 |
| Setup failing / total endpoints | 951 / 9,193 | 951 / 9,193 | 27 / 9,070 |
| WHS, ns | +0.051 | +0.051 | +0.060 |
| THS / hold failures | 0 / 0 | 0 / 0 | 0 / 0 |
| Worst pulse-width slack, ns | +4.500 | +4.500 | +4.500 |
| LUTs | 3,030 | 3,030 | 2,424 |
| Fabric FFs | 1,867 | 1,867 | 1,680 |
| RAMB36 / RAMB18 | 176 / 6 | 176 / 6 | 176 / 6 |
| BRAM tiles | 179 | 179 | 179 |
| DSP48E1 | 11 | 11 | 19 |
| Complete-model cycles | 4,783,479 | 4,783,479 | 4,783,479 |

Candidate 2 gains 2.357 ns WNS and 531.162 ns TNS, with 924 fewer failing endpoints, 606 fewer LUTs and 187 fewer fabric FFs. The cost is eight additional DSPs. Synthesis counts are separate: baseline/candidate 1 use 2,939 LUTs, 1,846 FFs, 179 BRAM tiles and eleven DSPs; candidate 2 uses 2,418 LUTs, 1,659 FFs, 179 BRAM tiles and nineteen DSPs. Acceptance uses the completed routed measurements, not these synthesis estimates. Only one comparable route was run per candidate, so this is not a placement-variability study.

### Actual DSP mapping

The routed primitive properties (`vivado/build/fc1_mac_20261015/candidate2_dsp/board/analysis_route/primitive-summary.json`; historical path) and mapped Verilog confirm four fused MAC DSPs, one in each Conv/Linear stage:

| Function | Count | AREG | BREG | MREG | PREG | USE_MULT | Pre-adder |
| --- | ---: | ---: | ---: | ---: | ---: | --- | --- |
| MAC multiply/accumulate | 4 | 1 | 0 | 0 | 1 | MULTIPLY | Unused |
| Adjacent bias addition | 4 | 1 | 1 | 0 | 0 | NONE | Unused |

The existing activation state is absorbed into AREG; the existing accumulator is absorbed into PREG. The weight path enters unregistered B and still performs multiplication/accumulation before PREG captures it. First selects zero versus feedback, enable controls accumulation, and synchronous reset clears the state. No MREG stage is inserted. The MAC's logical 32-bit result and modulo-2³² behavior are retained even though the physical DSP arithmetic and cascade are 48 bits wide; only the required low result bits escape the arithmetic.

Vivado additionally implements each adjacent, still-separate bias addition using a second DSP, with the existing bias state in A/B registers and PREG=0. Thus the observed cost is eight DSPs rather than the initial four-DSP estimate. Source bias scheduling/addition was not folded into the MAC or changed. The other eleven DSPs remain the existing requantization/shared-convolution-address resources. The pre-adder is disabled (`USE_DPORT=0`). All 114 inspected weight BRAM primitives still have `DOA_REG=DOB_REG=0`; parameter read latency remains one clock. Fabric FF savings reflect absorbed state and optimization, not removal of the logical state or a cycle reduction.

### Functional and cycle comparison

| Check | Candidate 1 | Final candidate 2 |
| --- | --- | --- |
| Focused tests, eight suites | 34/34 pass | 34/34 pass |
| Parameter-interface trace fingerprints | All 20 match baseline | All 20 match baseline |
| MNIST integer nodes | 16/16 pass | 16/16 pass |
| Complete MNIST ModelTop | Exact output, 1/1 saved vector | Exact output, 1/1 saved vector |
| Saved FPGA RTL through UART pins | Two exact transactions, no fault | Two exact transactions, no fault |

| Measured boundary | Baseline | Candidate 1 | Candidate 2 |
| --- | ---: | ---: | ---: |
| FC1 NodeTop | 806,213 | 806,213 | 806,213 |
| FC2 NodeTop | 2,713 | 2,713 | 2,713 |
| Complete ModelTop tensor transaction | 4,783,479 | 4,783,479 | 4,783,479 |
| FPGA final input acceptance → first model output | 4,782,685 | 4,782,685 | 4,782,685 |
| UART request/response, each transaction | 11,675,403 | 11,675,403 | 11,675,403 |

Every one of the sixteen node cycle counts matches the baseline, not only FC1/FC2. Tensor counts include the test's setup, accepted inputs and receive loop through final output. UART uses the original 868-clock/bit harness including its final one-bit guard, checks ten output bytes per transaction, and exercises serializer backpressure and restart without reset. These are measured simulation clocks, not board latency measurements. Native tools remain Verilator 5.044, sbt 1.12.15 and Java 17.0.18. Reference outputs and arithmetic widths were not changed to obtain a pass.

The measured emitted RTL differs only in the two MAC synthesis attributes and source-location comments; the MAC logic matches the baseline after removing those, and the other 48 module bodies are byte-identical. Measured FPGA RTL SHA-256 is `611da33a798881c93129bb35997b24e64054e5dbfc2617c050b3fb7fa1abbdb1`; pooling baseline is `88c741bfea88d28de75446527deeb2212868ee5cdf083c0d010b02a29db8ec31`. Per-node cycles (`vivado/build/fc1_mac_20261015/candidate2_dsp/node-cycle-comparison.json`; historical path), RTL comparison (`vivado/build/fc1_mac_20261015/candidate2_dsp/rtl-comparison.json`; historical path), source diff, identities, JUnit and UART logs are preserved. Simulation covers the exercised cases; no formal equivalence, post-route numerical simulation or physical-board measurement was performed.

After measurement, the working tree's annotation formatting changed only in line breaks/indentation. The exact measured source remains saved. Current source recompiles and elaborates to identical RTL after source comments are removed; its regenerated FPGA RTL hash is `fcf3013ea8f6bc0a324c3b2215256a51ba2e02d5514ebc150c10c4bc24fb90d6`. Both snapshots and the format/elaboration check (`vivado/build/fc1_mac_20261015/candidate2_dsp/final-format-check.json`; historical path) are preserved. No timing change is attributed to formatting.

### Remaining timing paths

The new worst path is `network/executor/stage_10/linear/weightMem/data_reg_8_4/CLKARDCLK` → `network/executor/stage_10/linear/mac/accumulator_reg/B[4]` (DSP48E1), with −0.551 ns slack. Reported data delay is 6.755 ns (3.545 ns logic, 3.210 ns routing), −0.225 ns skew and three explicit levels: RAMB36E1 cascade, LUT4 and LUT6. The DSP B-input setup requirement is 3.536 ns and includes its unregistered multiply/ALU path to PREG. Consequently, comparing 6.755 ns directly with the old 12.631 ns data-delay field overstates the reduction: the endpoint primitive and its setup requirement changed. The 2.357 ns routed slack gain is the valid clock-budget comparison.

| Worst reported path into each cone | Baseline slack, ns | Candidate 2 slack, ns |
| --- | ---: | ---: |
| FC1 MAC | −2.908 | −0.551 |
| Conv1 MAC | −0.594 | +0.189 |
| Conv2 MAC | −1.473 | +0.532 |
| FC2 MAC | −0.564 | +1.494 |
| Pool1 controller → activation memory | +0.081 | +0.728 |
| Pool2 controller → activation memory | +0.538 | +1.332 |

Each row is that cone's current worst path, not necessarily the same physical endpoint or input operand as before. In particular, FC2's current worst enters its registered activation input from activation BRAM. Pooling source is unchanged; its timing differences arise from placement/routing. DSP-internal feedback is no longer a fabric register-to-register net; the old FDRE-feedback query returns no paths after absorption, so no fabricated feedback slack is reported.

The remaining top-path reports (`vivado/build/fc1_mac_20261015/candidate2_dsp/board/analysis_route/top-paths.json`; historical path) include Softmax divider `bitIndex_reg[4]/C` → `result_reg[5]/D` at −0.437 ns and executor `state_reg[0]/C` → activation-memory `memoryB/ram_reg_0_15/ADDRBWRADDR[3]` at −0.178 ns. These are reported remaining failures, not newly attributed source regressions: their logic is unchanged and no matched targeted baseline reports were collected for them.

The candidate is fully routed, 5,343/5,343 routable nets with zero routing errors. Hold and pulse-width violations are zero; internal endpoints are constrained, with no missing clocks or combinational loops. Effective XDC, clock interaction, CDC, exceptions, methodology and DRC reports are retained. Existing RESET/RX/TX I/O-delay coverage gaps and RAM/board-configuration warnings remain unchanged in scope; no waiver or relaxed constraint was used. Optional QoR assessment was not retried after the established BASIC-license limitation. The unchanged setup gate rejected bitstream generation after the completed route and saved checkpoint. This is a retained timing improvement, not 100 MHz closure or external-interface signoff.

## Next controlled experiment

To attack the remaining FC1 dependency, test a Linear-only registered weight response while preserving II=2: capture the RAM response, keep its activation/first metadata aligned, and commit while accepting the next feature on the existing alternate clock. Evaluate the final drain explicitly. A reasonable hypothesis is about one extra cycle per output group, 128+10=138 model clocks (approximately 0.0029%), rather than an extra cycle for every feature. That is an estimate for a future experiment, not a measured result or a change included here. It should be accepted only with the same exact traces adjusted for the intentional drain, node/model checks and routed comparison.

Such a change alone cannot establish whole-design closure: the observed Softmax divider and executor-to-memory-address failures also require separate diagnosis. A product-only DSP preference is another independent option if reducing the four bias-adder DSPs is worthwhile, but its mapping and routed timing must be measured. The retained candidate deliberately keeps the measured cycle-preserving implementation.
