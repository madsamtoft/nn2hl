# Banked read arbitration timing experiment

**Result: reject both one-hot refactors. Standard MNIST P=16 timing did not close.**
The pairwise and prefix forms passed functional equivalence and preserved 305,161
execution cycles, but routed WNS regressed to −0.318 ns and −0.968 ns respectively.
The original production source has been restored byte-for-byte. Only focused
tests and this report remain as repository changes.

## Original behavior (recorded before changing the selector)

Each bank independently examines every registered request slot. A lane is eligible
when its needed bit is set and its address matches the bank (and lane half for
the optional dual-port layout). `PriorityEncoderOH` chooses the lowest lane index
within each slot; `Mux1H` selects its address. All eligible lanes with that same
row receive the broadcast. A slot is a candidate only when reserved and containing
an eligible lane.

The original slot selector forms `afterHead(s) = candidate(s) && s >= readHead`.
It priority-encodes both `afterHead` and the complete candidate vector and chooses
the former if nonempty. Thus order is `head..slots-1, 0..head-1`. This is relative
to the response FIFO head, which advances on response acceptance; there is no
separate per-bank round-robin head. Banks can issue younger slots independently.
For four slots, no candidate gives zero winner, address and grant mask; read
issue is disabled. Pending slot/mask registers update only on an enabled issue.
The singleton-depth `Mux1H` implementation passes its sole payload even when
unselected; this existing inactive-port behavior must also remain unchanged.

Both address mux levels already use one-hot masking/reduction. The optimization
target is the dependency through two slot encoders, the after-head nonempty
reduction and fallback mux before the address reduction. No address acceptance
bypass or register changes are needed.

Baseline physical measurements and checkpoint identities are described in
[mnist-p16-timing-investigation.md](mnist-p16-timing-investigation.md).
Experiment outputs are isolated under `build/banked-arbitration-optimization/`.

## First candidate expression

Only the four-slot case changes. For winner slot `s`, each other slot `o` blocks it
when eligible and preceding it in circular order:

- `o < s`: `head <= o || head > s`.
- `o > s`: `head > s && head <= o`.

`winner(s) = candidate(s) && !OR(blockers(s))`. The head orders are `0,1,2,3`,
`1,2,3,0`, `2,3,0,1`, and `3,0,1,2`. These pairwise tests compute the four
winner bits in parallel, without selecting among four separately instantiated
head-specific networks. All comparisons are against elaboration-time constants.
The six Boolean inputs (four candidates and two head bits) permit a compact
four-slot truth function, but actual LUT factoring and physical delay must be
measured; this input count alone is not evidence of a mapped single-LUT cone.

The package-private helper is combinational and inlines into the existing memory
module. Other positive power-of-two depths retain the original network. The
existing lane encoder, duplicate mask, `Mux1H` address/mask reductions,
`OHToUInt` pending-slot metadata and every register update remain unchanged.
There is no request-acceptance bypass, rotation, modulo, extra RAM access or cycle.

## Verification method

The test keeps the original after-head/two-encoder/fallback network independently
of the candidate helper. For depths 1, 2, 4 and 8 it compares all masks and valid
heads, including one-hot winner, encoded metadata slot and masked address, with a
host oracle that scans `head..end` then `0..head-1`. Four slots cover all 64 cases.
A separate software truth-table comparison of the direct equations against the
original masked-priority algorithm also passed all 64 cases; its table is retained
in the experiment directory.

Existing memory stress coverage was extended to scalar P=16. It includes distinct
banks, same-bank different rows, duplicate broadcasts, multiple eligible lanes,
FIFO stalls, insertion/retirement, reset/restart and repeated transactions.
Baseline and candidate physical-read/write and response trace fingerprints are
retained for comparison, including cycle positions. A test-harness expectation
initially failed for depth 1's inactive address; the expectation was corrected to
preserve the original singleton `Mux1H` behavior.

The original-network baseline ran all four requested suites (actual packages:
`memory.BankedActivationMemorySpec`, `generator.BankedReadDispatcherSpec`,
`model.ParallelExecutionSpec`, `model.ParallelConvSpec`): **140 tests, 139 passed,
1 test-harness expectation failure**, no aborted suites (1,891 seconds).
All existing tests and the added scalar P=16 memory stress tests passed. The lone
failure was the new singleton inactive-address expectation described above.

## Emitted RTL comparison

The retained baseline board RTL SHA256 is
`845a531929bbf052355f4234a4e03d3ea7c199353b50b77415f33eb2f51e008f`;
candidate SHA256 is
`d245561c853d16585930f43d0df453d485c0b1d3a12de1c89cf39cd6ef70c77a`.
`comparison.json`, `rtl-scope-check.json` and extracted `baseline/fabric.sv` and
`candidate/fabric.sv` retain the comparison. After removing comments/whitespace,
**all RTL outside the memory module is identical**. Clock-generator and parameter
memory Verilog, input configuration and clock-output files are byte-identical.

| Emitted fabric property | Original | Candidate |
|---|---:|---:|
| Register declarations | 1,696 | 1,696 |
| Declared register bits | 30,766 | 30,766 |
| `afterHead` identifier occurrences | 192 | 0 |
| Slot priority ternary declarations (`_selected_T_*`) | 128 | 0 |
| Module text lines | 50,866 | 50,966 |

These are emitted RTL statistics, not mapped utilization. Longer RTL text here
expresses parallel blocker terms, and does not establish a resource increase.
The original four-wide address mask/OR reduction is retained rather than
rewritten into another equivalent Chisel expression. Both local lane selection
and final slot selection already used `Mux1H`; changing those alone would not
remove an existing priority mux. The candidate still encodes the winning slot
only for registered return metadata, outside the selected-address dependency.

The corrected candidate completed **140/140 tests across all four suites**, no
failures or aborted suites (1,120 seconds), with verification enabled and Verilator
5.044. `sbt compile` passed separately in that invocation. All **365 benchmark and
trace info lines** match the original run exactly; this includes all **166 physical
memory/response/dispatcher fingerprints** and synthetic execution-cycle results.
The exhaustive hardware selector test covers 2,122 mask/head combinations across
its four depths, including all 64 four-slot states.

## Standard Vivado run

The candidate uses `make compile-model MODEL=mnist PARALLELISM=16` with only output
paths overridden, then `make -f vivado/Makefile build` with the same model/P and
isolated RTL/build directories. All production scripts and constraints are
unchanged. Tool version is **Vivado 2026.1 build 6511674**, part
`xc7a200tfbv484-2`, `ShengtengMiniTop`, scalar banks, two synthesis/implementation
threads, default implementation strategy and standard pre-route physical
optimization enabled. The board remains 50 MHz input / PLL-generated 100 MHz.
There is no extra post-route physical optimization command in this experiment.

The baseline's original routed error checkpoint and the separate successful
post-route Explore checkpoint remain at their original paths. Their hashes and
the original generated board RTL hash were recorded before the build in
`preserved-hashes.txt`. All candidate generation, implementation and test outputs
are isolated; no saved model, manifest, reference or initialization was generated
or replaced. Strict reference preflight passed (44 hashed reference files, 16
expanded nodes); full identities and saved input/output hashes are retained in
`candidate-provenance.json` and the existing `elaboration.json`/`reference.json`.

| Synthesis resource | Original synthesis | Candidate synthesis | Delta |
|---|---:|---:|---:|
| LUTs | 55,835 | 55,805 | −30 |
| FFs | 20,552 | 20,532 | −20 |
| BRAM tiles | 165 | 165 | 0 |
| DSPs | 280 | 280 | 0 |

Synthesis can merge/remove registers differently after changing combinational
logic; the declared RTL state and all register-update semantics are unchanged.
These counts must not be compared as deltas against the baseline's routed counts.

## Saved-model latency and numerical results

Strict `top.ModelTopTest` passed at every requested representative P, plus scalar
P=1/2, using the same saved integer-reference vector 0 and unchanged artifacts.
No legacy compatibility or tolerance was enabled. These are ModelTop simulation
execution counts, frozen at compute completion, not UART transaction latency or
physical-device measurements. Total transaction counts also include input/output
transfer and the initial setup clock.

| P | Historical execution benchmark | Candidate execution cycles | Candidate transaction cycles | Exact output |
|---|---:|---:|---:|---|
| 1 | 4,701,000 | 4,701,000 | 4,701,797 | Pass |
| 2 | 2,346,866 | 2,346,866 | 2,347,271 | Pass |
| 4 | 1,174,004 | 1,174,004 | 1,174,211 | Pass |
| 8 | 587,545 | 587,545 | 587,653 | Pass |
| 16 | **305,161** | **305,161** | 305,219 | Pass |

The benchmark column comes from `notes/BENCHMARK.md` and the requested P=16
baseline; it is not a newly executed original-network saved-model simulation.
The original/candidate synthetic execution suite comparison is newly executed
and cycle-identical. Logs: `model-p{1,2,4,8,16}.log` in the experiment directory.

## First routed candidate: rejected

The pairwise blocker expression **does not improve standard timing**. The final
saved timing report (rather than router estimates) reports **−0.318 ns WNS,
−12.800 ns TNS, 141 failing setup endpoints**, WHS **+0.035 ns** with zero hold
failures, and zero unconstrained internal endpoints. The router estimate was
−0.323/−13.305 ns; these are separate analyses and are not substituted for the
saved final report. Its routed error DCP is preserved under
`candidate/vivado/board/project/nn_mnist_int8.runs/impl_1/`.

See the final three-way routed table below for all metrics.

The new worst launch is `fabric/needed_0_3_reg`, capturing at
`fabric/memoryA_bank_2/ram_reg/ADDRBWRADDR[8]`. It remains a read-selection path,
with 86.1% routing delay and nine LUT levels (LUT2 ×1, LUT3 ×1, LUT4 ×1,
LUT5 ×4, LUT6 ×2). Launch-net fanout is 37; a winning-slot net has fanout 43.
The net clock skew is −0.233 ns, versus +0.011 ns on the original worst path.
Thus both routing and a less favorable launch/capture placement contribute;
the 0.299 ns WNS regression is not solely additional cell delay.

The emitted network changed, and synthesis was slightly smaller, but the actual
mapped/routed selection cone became deeper and routed LUT use rose by 356.
This rejects the assumption that direct one-hot source equations necessarily map
into a shallower physical path. Standard pre-route physical optimization ran
on this candidate (−0.006 ns placement estimate to 0.000 ns); it had skipped setup
optimization on the original +0.098 ns estimate. Its enable/settings were identical.
No post-route recovery was attempted.

Read-only checkpoint inspection exported both synthesized netlists and the routed
candidate netlist under `inspection/`. The same original launch/bank-6 cone is
structurally different: the synthesized paths selected for that cone have eight
LUTs originally and nine for the pairwise candidate (the synth report also counts
the launch FDRE as a logic level). These reopened synthesis checkpoints report
infinite slack without linked execution clocks, so their unplaced delay estimates
are used only to inspect structure, not as timing acceptance evidence.
The candidate's routed original launch/bank-6 cone has +0.589 ns worst slack,
8.616 ns data delay and nine LUTs. This does not rescue the design: the new
`needed_0_3`/bank-A2 path fails. Full paths/net fanouts and LUT connectivity are
retained in `original_cone.rpt`, `read_address_cones.rpt` and `netlist.v`.

## One alternative: shared prefixes

After measuring and rejecting the first expression, the sole alternative shares
`A(s) = candidate(s) && head <= s`. For each slot it computes:

- `lower`: OR of all candidates with smaller indices.
- `lowerAfterHead`: OR of `A` with smaller indices.
- `higherAfterHead`: OR of `A` with larger indices.

The winner is
`candidate(s) && !lowerAfterHead && (head <= s || !(lower || higherAfterHead))`.
All reductions are parallel over constant index ranges. The expression factors
the wrap condition out of individual blocker terms, keeps one-hot address/mask
selection, and retains the original fallback for depths other than four.
A separate software comparison passed all 64 combinations before elaboration.
Outputs and logs are isolated under `prefix/` and `prefix-*.log`; the first
candidate's RTL, source snapshot, reports and checkpoints remain preserved.

The prefix alternative's board RTL SHA256 is
`01dbde98b484580d3cde0d3a34407ffe89a794a6ce1fb099a621be9dc6f7b2a0`.
It has 50,917 fabric text lines, zero slot-priority ternary declarations, and
exactly the original 1,696 register declarations / 30,766 declared bits. RTL
outside the memory module remains identical after comments/whitespace are removed.
`prefix/source.diff`, `prefix/BankedActivationMemory.scala`, `prefix/rtl-summary.json`
and the generated elaboration manifest preserve its exact source and RTL identity.

The prefix alternative passed **140/140 regressions** (1,368 seconds), including
the exhaustive hardware selector test. All 365 benchmark/trace info lines remain
identical to the original run (`prefix/trace-comparison.json`). Production
compilation passed. Synthesis reports **55,108 LUTs, 20,531 FFs, 165 BRAM tiles,
280 DSPs**: deltas **−727 LUTs / −21 FFs / 0 BRAM / 0 DSP** versus original
synthesis. This is a materially different mapped result from the pairwise
candidate, not merely shorter source text. Routed timing remains a separate check.

All saved-model runs reuse
`verification/vectors/mnist_int8/reference.json`, SHA256
`80a07ba85da0fcf0ed5e93636df1b2d7cc2346363ee140dbb30318ef34fe2593`.

All five strict saved-model runs also passed for the prefix alternative. Every
execution and transaction count equals the corresponding pairwise-candidate
entry in the table above, including **305,161 execution cycles at P=16**.
`prefix-model-p{1,2,4,8,16}.log` and `prefix/model-comparison.json` retain these
measurements; there were no output mismatches or cycle-count changes.

## Final routed comparison and recommendation

| Final routed metric | Original | Pairwise | Shared prefix |
|---|---:|---:|---:|
| WNS (ns) | −0.019 | −0.318 | **−0.968** |
| TNS (ns) | −0.019 | −12.800 | **−74.129** |
| Failing setup endpoints | 1 | 141 | 395 |
| Worst-path LUT levels | 8 | 9 | 9 |
| Data-path delay (ns) | 9.445 | 9.501 | 10.273 |
| Routing delay (ns) | 7.877 | 8.177 | 8.579 |
| Cell delay (ns) | 1.568 | 1.324 | 1.694 |
| LUTs | 52,572 | 52,928 | 52,117 |
| FFs | 20,792 | 20,772 | 20,771 |
| BRAM tiles | 165 | 165 | 165 |
| DSPs | 280 | 280 | 280 |
| WHS (ns) | +0.058 | +0.035 | +0.048 |
| Failing hold endpoints | 0 | 0 | 0 |
| Unconstrained internal endpoints | 0 | 0 | 0 |
| Worst pulse-width slack (ns) | +3.870 | +3.870 | +3.870 |

These are the final saved reports, not router estimates. The prefix router
estimate was −0.933 ns WNS / −72.957 ns TNS. It saved 455 routed LUTs and 21 FFs
relative to the original, but failed setup substantially worse. Its new worst
path is:

```text
fabric/writeHead_reg[0]
  -> write request/address selection and RAM address control
  -> fabric/memoryB_bank_1/ram_reg/ADDRARDADDR[10]
```

This is a write-address path, with nine LUTs (LUT2 ×1, LUT3 ×2, LUT4 ×1,
LUT5 ×1, LUT6 ×4), 83.5% routing delay and −0.110 ns net clock skew. The source
write-arbitration logic was unchanged; synthesis factoring and physical placement
changed across the memory fabric. Reducing the read selector's source network
and total mapped LUT count did not improve the complete implementation's worst
path. No write-path fix or additional hardware optimization was attempted.

**Recommendation: retain the original production implementation.** Neither
candidate meets the minimum WNS≥0/TNS=0 target; neither establishes the preferred
+0.1 ns margin. This experiment therefore does **not** achieve standard-flow
100 MHz closure. There was one clean standard implementation per expression,
not a repeated-route placement-sensitivity study. The measured regressions do
not justify retaining either candidate or spending extra routes to claim robust
closure. The original failing checkpoint and successful Explore checkpoint are
preserved; no candidate used that recovery step.

Both experiments' actual production source snapshots, generated board RTL,
elaboration/input identities, synthesis and implementation projects, routed error
checkpoints, reports and logs remain isolated in the experiment directory.
`routed-comparison.json` records the extracted final metrics. `inspection/` holds
read-only exports of synthesized/routed netlists, original-cone and global setup
paths, fanouts, hold, route-status, DRC, methodology and CDC reports.

After rejecting both variants, `BankedActivationMemory.scala` was restored to its
original bytes. The exhaustive prefix expression is retained **only in test
scope**, explicitly labeled as an experiment; its equivalence does not imply a
timing benefit. The extended P=16 memory regression remains. No production
operators, execution stages, queue/bank counts, RAM interfaces/latency, clocks,
constraints, model data, references or Vivado scripts were changed in the final
working tree. No pipeline or profiling hardware was added.

The original launch/bank-6 read cone is not the final design bottleneck:

| Same launch register to bank-B6 read-address cone | Original | Pairwise | Prefix |
|---|---:|---:|---:|
| Synthesized LUT count (excluding launch FDRE) | 8 | 9 | 8 |
| Routed worst slack (ns) | −0.019 | +0.589 | +0.759 |
| Routed data delay (ns) | 9.445 | 8.616 | 8.716 |
| Routed net delay (ns) | 7.877 | 7.238 | 7.497 |
| Routed LUT count | 8 | 9 | 8 |

The worst capture row bit within this cone differs between implementations; this
compares the whole launch/bank cone, not identical placed cells. The prefix
read path from slot-2/lane-2 address bit 1 to bank-A3 `ADDRBWRADDR[12]` still fails
at **−0.414 ns**, through eight LUTs, 9.751 ns data / 8.478 ns routing. Thus even
the read-address frontier did not close after the originally reported cone
improved. The new global write-head launch net has fanout 130, followed by a
111-sink net, and a final two-sink BRAM-address net takes 1.647 ns. These measured
paths support rejecting both forms; area reduction alone did not address the
fabric's physical timing sensitivity.

Read-only reopening confirms both candidates are fully routed: 90,027/90,027
routable nets for pairwise and 89,138/89,138 for prefix, with **zero routing
errors**. Both have zero no-clock, unconstrained-internal-endpoint, generated-clock
and combinational-loop issues. Hold and pulse-width checks pass; setup fails.
DRC/methodology/CDC reports remain separate evidence, not a claim of full device
signoff. The exported simulation/native build workdirs were reused between runs;
per-variant simulation-SV hashes were not archived. The explicitly archived board
RTL hashes above identify FPGA elaborations, not verification/profiling-enabled
simulation RTL.

Final preservation checks confirm all **70 original production/build source
hashes** match the original board elaboration. The original failing DCP still has
SHA256 `f8c0fba2e148e779a4165da9bc1ba6c182fac53c840f65b6ef01319822b15ed8`.
The saved reference manifest, original generated board SV, baseline-copy DCP and
successful Explore DCP all pass their before/after SHA256 checks; see
`preservation-check.json` and `preserved-hashes.txt`.

Final checks on the restored production source passed: `sbt compile`, the
exhaustive test-only selector comparison, all **four P=16 memory cases**, and a
fresh strict saved-MNIST P=16 `top.ModelTopTest`. The fresh original implementation
also measured **305,161 execution / 305,219 transaction cycles**, with exact output.
This directly verifies the original P=16 cycle benchmark as well as both
candidates. `restored-checks.log` records all six successful selected tests and
the compilation result. `git diff --check` passed. Final tracked-source changes
are limited to the memory tests; this document is the sole new documentation file.
