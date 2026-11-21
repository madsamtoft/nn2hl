# Small ResNet P1 Add mapping experiment

C1 is **rejected**: routed WNS/TNS and failing-endpoint counts regress, while
reference-model outputs and measured inference cycles remain unchanged. The
production Add source is restored; the failed trial remains preserved.

The later exact-table and rounding-folding trials are in the
[cumulative C2–C5 history](small-resnet-p1-memory-experiments.md), ending with
accepted C5 at +0.165 ns routed WNS and unchanged inference cycles.

C1 changes only the synthesis mapping preference of the two constant products
in `operators/QuantizedAdd.scala` to `use_dsp="no"`. Arithmetic precision,
rounding, saturation, activation, stream acceptance and register boundaries must
remain identical to the investigated baseline. The target remains
`ShengtengMiniTop`, `xc7a200tfbv484-2`, 100 MHz, P=1, `PIPELINING=0`, with the
production clock and asynchronous constraints.

## Required record for every candidate

Record the following before accepting or rejecting any candidate:

- Final routed WNS and TNS, with report/checkpoint identity. A synthesis or
  router estimate cannot stand in for final routed timing.
- Failing endpoint counts per actual Vivado clock/path group and per structural
  family: residual Add, shared memory, Conv weight-to-DSP, and any new family.
  Retain the endpoint export so a moved bottleneck is visible.
- Absolute LUT, FF, DSP, RAMB36, RAMB18 and BRAM-tile utilization, plus deltas
  against the same baseline. Keep synthesis and routed counts separate.
- Functional reference-test commands, exact cohort identity, nonzero executed
  test/vector counts, results, failures and logs.
- Measured inference cycles and their difference from baseline on the identical
  saved vector and simulation settings. Record transaction cycles separately.

If a stage cannot complete, retain its failure and record its metric as
unavailable with the reason. Do not substitute an estimate or treat missing
functional/cycle evidence as a pass.

Evidence and the machine-readable comparison are under
[`build/timing-investigation/small-resnet-p1-add-c1/`](../build/timing-investigation/small-resnet-p1-add-c1/).
The original routed baseline and its evidence remain at the paths recorded in
the [timing investigation](small-resnet-p1-timing-investigation.md).

## Reference cohort used for comparison

The first unmodified baseline run failed strict preflight before simulation.
The original manifest includes separate `Add_ReLU`, `Add_1_ReLU`, and
`Add_2_ReLU` node entries, whereas the current model loader and reference graph
fuse those activations into Add. Every original file still matches its declared
SHA-256; the expansion layout is stale. The original cohort remains unchanged.

An isolated derived cohort selects the current 29 expanded nodes. For each fused
Add, its expected output is copied byte-for-byte from the corresponding original
post-ReLU output. All other node vectors and the model input/final output are
copied unchanged. The derived manifest removes the six obsolete separate-ReLU
entries and records the three selected post-ReLU output hashes at their fused
Add paths. No numerical reference values were recalculated.

Strict provenance validates all 82 hashed files with no missing guarantees.
The derived manifest SHA-256 is
`df3399c5d0d41f561964a07a8e04ba60566b0a64e5a104a5f28f72ffcf674b1a`;
the original is
`38a7534fe820ffb3faafe2f59015221ad241f6d47cca87204b1112b12ef1dbd4`.
The exact copy/remapping record is
[reference-cohort-conversion.json](../build/timing-investigation/small-resnet-p1-add-c1/reference-cohort-conversion.json).
Both baseline and candidate use this same derived cohort in the test fork's
isolated working directory. Legacy reference compatibility is disabled.

## Final routed results

**Reject C1.** It removes the Add DSP cascades but makes the worst setup slack
1.016 ns worse, increases the setup deficit by 281.990 ns, and adds 309 failing
endpoints. Final measurements come from the completed route, not the router's
intermediate −6.626 ns / −530.733 ns estimate.

| Metric | Baseline | C1 | C1 minus baseline |
|---|---:|---:|---:|
| Final routed WNS | −5.603 ns | **−6.619 ns** | −1.016 ns |
| Final routed TNS | −247.464 ns | **−529.454 ns** | −281.990 ns |
| Failing setup endpoints | 205 | **514** | +309 |
| Worst hold slack / total hold deficit | +0.085 / 0 ns | +0.079 / 0 ns | −0.006 / 0 ns |
| Worst pulse-width slack / total deficit | +4.500 / 0 ns | +4.500 / 0 ns | 0 / 0 ns |
| Routed LUTs | 2,632 | **3,494** | **+862** |
| Routed FFs | 2,021 | **2,025** | **+4** |
| Routed DSP48E1s | 59 | **47** | **−12** |
| Routed RAMB36E1 / RAMB18E1 | 50 / 16 | **50 / 16** | **0 / 0** |
| Routed BRAM tiles | 58 | **58** | **0** |
| Synthesis LUTs / FFs / DSPs | 2,735 / 1,938 / 59 | 3,602 / 1,942 / 47 | +867 / +4 / −12 |

All failing paths in both runs belong to the actual Vivado path group
`clk_out1_nn2hl_clock_wizard`. It has **205 → 514** failing endpoints; no other
reported clock/path group has failing endpoints. The structural partition below
accounts for every endpoint and includes newly failing families rather than
forcing them into the baseline categories.

| Structural path group | Baseline failing endpoints | C1 failing endpoints |
|---|---:|---:|
| Residual Add outputs | 32 | 32 |
| Activation-memory ports | 159 | 382 |
| Handler response registers | 0 | 3 |
| Traversal control/reset | 0 | 82 |
| Flattened RAM-address register enables | 0 | 12 |
| Parameter-ROM enables | 0 | 3 |
| Conv weight ROM → MAC DSP B input | 14 | 0 |
| **Total** | **205** | **514** |

The Add output partition remains stage 3: eight, stage 7: eight, stage 11: 16.
C1's activation-memory failures comprise 355 read-address, 15 write-port enable
and 12 write-data endpoints. Its additional traversal/control failures are
27 under `controller_2`, 36 under `sharedWindow`, and 19 under `skipTraversal_2`.
The new control families launch from `handler/pending_reg` and reach synchronous
reset or enable pins through shared admission/ready logic. They were previously
passing; their source-level logic was not changed by C1. These are whole-design
placement/routing consequences of the new Add mapping, not extra pipeline stages.

The baseline worst path has 15.277 ns data delay, comprising 9.741 ns cell delay
and 5.536 ns net delay, with 16 logic levels, eight CARRY4s and two DSP48E1s.
C1's worst path is:

```text
handler/memoryA/ram_reg_0_7/CLKBWRCLK
  → LUT/carry implementation of the primary constant product
  → widened sum → round-to-even → activation/saturation
  → stage_11/add/product_i_7_psdsp/D
```

Its delay is **16.428 ns: 9.572 ns cell and 6.856 ns net**, with **22 logic
levels and 17 CARRY4s**, and no DSP in the Add hierarchy. Thus removing DSPs
reduces the measured worst-path cell delay slightly but introduces a longer
carry structure and more routing; the complete path gets slower. The endpoint's
`psdsp` spelling does not imply an active DSP multiplier in this path.

C1 fully routes all **8,720 routable nets with zero routing errors**. Its clock
audit passes. The normal build fails its unchanged timing gate (Make exit 2),
which retains `ShengtengMiniTop_routed_error.dcp`; it produces no accepted
bitstream. No constraint was weakened and no board was programmed.

The candidate uses an independent workspace containing the same model,
parameters, precision, P, clock settings, constraints and default synthesis /
placement / physical optimization / routing commands. Both vendor worker thread
limits remain two. Generated RTL is byte-equivalent after removing only source
comments, whitespace and the six new `use_dsp="no"` attributes. Candidate RTL
SHA-256 is
`92aa3d2708ae4c4e655a9d434e19d49c5ed50dba510268c91ccdd8e6e62829ca`.

The independently reopened checkpoint confirms the reported WNS/TNS and
utilization. Preserve these supporting files:

- [Final timing](../build/timing-investigation/small-resnet-p1-add-c1/candidate/analysis/final_timing.rpt),
  [utilization](../build/timing-investigation/small-resnet-p1-add-c1/candidate/analysis/final_utilization.rpt),
  and [hierarchical utilization](../build/timing-investigation/small-resnet-p1-add-c1/candidate/analysis/final_hierarchy.rpt).
- [All 514 failing paths](../build/timing-investigation/small-resnet-p1-add-c1/candidate/analysis/all_failing_paths.rpt)
  and [endpoint export](../build/timing-investigation/small-resnet-p1-add-c1/candidate/analysis/failing_paths.tsv).
- [Source patch](../build/timing-investigation/small-resnet-p1-add-c1/candidate/source.patch),
  [RTL comparison](../build/timing-investigation/small-resnet-p1-add-c1/candidate/rtl-functional-comparison.json),
  and [build status](../build/timing-investigation/small-resnet-p1-add-c1/candidate/fpga-build.status.json).

## Functional results and cycle comparison

The complete-model baseline passed one saved vector at **9,430,041 inference
cycles** and **9,430,838 transaction cycles**. Its combined model/node run
executed 30 tests: 27 passed and three Add node tests failed their input-length
checks before elaboration. The node suite expects N values while the existing
Add node vectors pack both operands as 2N values. This is a baseline harness
limitation; no assertion, input shape or reference was changed to suppress it.

C1's focused `model.ResidualExecutionSpec` passed all **five** tests, including
stalls/restarts, paired operands, projection/Skip ownership and final-write
completion. `make test-operators` passed all **101** tests, including all six
INT8/16/32 and ReLU combinations in `QuantizedAddSpec`.

The first candidate model attempt stopped before simulation because the isolated
workspace lacked `artifacts/small_resnet_int8.onnx`. The unchanged original file
was copied and its SHA-256 verified against the manifest; strict preflight then
passed. The complete-model test passed its one saved vector. The operator suite
was not repeated. The expanded-node suite completed with 26 passes and the same
three pre-elaboration Add length failures as baseline, including identical
failure conditions; no new failure appeared.

| Functional or cycle measurement | Baseline | C1 | Comparison |
|---|---|---|---|
| Complete-model saved-vector reference | 1 / 1 passed | **1 / 1 passed** | Same saved input and expected output |
| Inference execution cycles | 9,430,041 | **9,430,041** | **0 cycle delta** |
| Transaction cycles | 9,430,838 | **9,430,838** | **0 cycle delta** |
| Operator suite | Not repeated for baseline | **101 / 101 passed** | Includes six QuantizedAdd width/activation combinations |
| Focused residual execution | Not repeated for baseline | **5 / 5 passed** | Stalls, restarts, operand alignment, ownership and completion |
| Expanded-node references | 26 passed, 3 Add harness failures | **26 passed, same 3 Add harness failures** | Identical failure conditions, no new failure |

`ModelTopTest` measures inference execution with the production inference counter,
which freezes before output drain. Transaction cycles include tensor input/output
and the first transaction's setup cycle. These are RTL simulation measurements,
not host execution time or physical-board measurements.

The final `make test-model test-nodes` exits 2 because its node target fails;
the model target passes. The full node suite is therefore not green, despite
the passing complete-model, operator and focused residual checks. See the
[baseline log](../build/timing-investigation/small-resnet-p1-add-c1/baseline/reference-tests-cohort.log),
[candidate operator log](../build/timing-investigation/small-resnet-p1-add-c1/candidate/functional-tests.log),
[candidate model/node log](../build/timing-investigation/small-resnet-p1-add-c1/candidate/reference-tests-complete-assets.log),
and [focused residual log](../build/timing-investigation/small-resnet-p1-add-c1/candidate/residual-tests.log).
Commands and exit codes are retained in adjacent `*.status.json` files. Candidate
`sbt compile` and FPGA elaboration both exit 0.

The [machine-readable comparison](../build/timing-investigation/small-resnet-p1-add-c1/comparison.json)
contains every required field, endpoint partition, absolute/delta resource count,
cycle count and functional outcome, including failed attempts.

## Decision and next experiment

The production `QuantizedAdd.scala` is restored byte-for-byte to its baseline
snapshot. The failed candidate's full source patch, workspace, reports and logs
remain preserved as evidence.

The next Add experiment should use an explicit, exact INT8 constant-product
structure with bounded depth, such as the per-operand lookup option in the
investigation. C1 shows that merely forbidding DSP inference does not give
synthesis a sufficiently shallow implementation. Any next candidate must repeat
the complete timing, endpoint, resource, reference and cycle record above. It
must retain one rounding after the widened sum and avoid introducing latency
without an explicit alignment/cycle analysis. No second candidate is implemented
in this experiment.
