# Parallel execution scaling audit

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Read-only investigation, 2026-10-16; audited checkout `6ad8d9921942e4c181429de590fc59c0abda1b9c`. Only this report was added. No elaboration, simulation, synthesis, implementation, or checkpoint rewriting was performed.

MNIST scales almost perfectly in cycles through P=4, but less efficiently in LUTs. The immediate scaling risk is shared response/readiness and address routing: P=4 closes the internal 10 ns clock with only 0.120 ns margin. Activation BRAM does **not** grow; parameter partition mapping explains all 33 additional tiles. Improve shared control/routing before attempting P=8 acceptance; P=16 remains a projection.

## 1. Verified comparison baseline

The following are whole-`FPGATop`, **routed** resources, including UART. BRAM means 36 Kbit tile equivalents (`RAMB36 + RAMB18/2`). Execution cycles use the saved model-test setup/input/compute/output boundary, excluding UART transport; latency assumes the constrained 100 MHz clock, not measured board operation.

| P | Model cycles | Latency, ms | LUT | FF | BRAM | DSP | WNS, ns |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 4,701,797 | 47.018 | 1,595 | 1,252 | 131 | 19 | +0.626 |
| 2 | 2,346,486 | 23.465 | 3,710 | 4,145 | 142 | 36 | +0.724 |
| 4 | 1,173,628 | 11.736 | 8,208 | 5,597 | 164 | 72 | +0.120 |

Exact evidence directories (abbreviated R1/R2/R4 below):

| Evidence | R1 | R2 | R4 |
| --- | --- | --- | --- |
| Routed reports | P=1 (`build/parallel-linear/mnist-route/p1/reports`; historical path) | P=2 (`build/parallel-conv/static-mnist-route/p2/reports`; historical path) | P=4 (`build/parallel-conv/static-mnist-route/p4/reports`; historical path) |
| Checkpoint | P=1 (`build/parallel-linear/mnist-route/p1/post_route.dcp`; historical path) | P=2 (`build/parallel-conv/static-mnist-route/p2/post_route.dcp`; historical path) | P=4 (`build/parallel-conv/static-mnist-route/p4/post_route.dcp`; historical path) |

Each directory contains `route_utilization.rpt`, `route_hierarchy.rpt`, `route_timing.rpt`, `critical_paths.rpt`, `route_status.rpt`, `route_check_timing.rpt`, and synthesis reports. Parent directories retain `console.log`, `vivado.log`, and `effective.xdc`. These local build artifacts may be absent from another checkout.

Comparability checks:

- All three report headers identify Vivado 2026.1 build 6511674, `xc7a200tfbv484-1`, `FPGATop`, and routed state. Logs show default synthesis, six synthesis processes, then default opt/place/phys-opt/route. Saved configuration (`build/parallel-conv/configuration.json`; historical path) and route Tcl (`build/parallel-conv/route.tcl`; historical path) identify the flow. These are board-top implementations, not OOC estimates.
- All three effective XDCs have identical active commands: the 10 ns `sys_clk`, the same four port pin/IOSTANDARD assignments, and `current_instance`. File hashes differ because generated headers differ. The sole board XDC is `vivado/constraints/artix7_200t_mini.xdc`, SHA-256 `dfcf81923741b7bf4ba06b0f06e58b4e189f26373fa8c0d3cb0892737daa2ec4`; logs confirm its loading. No clock relaxation or added exception explains the results.
- Input identities (`build/parallel-conv/input-identities.json`; historical path), partition/RTL structure (`build/parallel-conv/structure.json`; historical path), and [saved reference](../../verification/vectors/mnist_int8/reference.json) match current MNIST artifacts. ONNX SHA-256 is `5db11bbba6d2cefc9f64f97cfc1fdb04fd106f97a967deb83fa01130fc54fb76`; reference SHA-256 is `a35d61e722c436c4a620b2a546da8446c0163d82a555ab52be2619429da13f02`. Every listed MNIST partition file and all five saved production files per P in `build/parallel-conv/static-fpga/mnist_int8/p{1,2,4}/` rehash correctly.
- Saved verification uses one seed-42 vector, batch one, integer comparison, fractional precision 32/24, Verilator 5.044; all 16 expanded nodes and model pass at each P. Original ONNX differs from the integer reference at one output by one; hardware equality is against the integer reference. Production disables verification, enables chaining/view elimination, and uses 100 MHz/115200 baud.
- The milestone started at `38d0fabd441ef225db19bd5da89079328b0b5af3` plus recorded changes. All 21 entries in source identities (`build/parallel-conv/source-identities.json`; historical path) match the audited checkout. P=1 deliberately reuses the matched Linear-milestone route: normalized RTL comparison (`build/parallel-conv/p1-rtl-comparison.json`; historical path) establishes unchanged hardware. P>1 intentionally changes scheduler and replicates scalar chains.

Do not substitute initial `mnist-route/p2,p4` routes, earlier scalar-fallback milestones, or historical 1,576-LUT MNIST. Current simple-MNIST artifacts/vectors have 21 mismatches against the saved input manifest; its earlier conflict results in [parallel Conv](parallel-conv.md) are historical supporting evidence, not a freshly identity-verified comparison. No MNIST mismatch was found.

## 2. Performance and parallel efficiency

Source of all stage/traffic values: model-cycles.json (`build/parallel-conv/model-cycles.json`; historical path), pointing to `mnist_int8-p1.log` and `static-references/mnist_int8-p2,p4.log`. Stage clocks span launch through physical completion. Define speedup `C1/CP`, efficiency `C1/(P*CP)`, cycles/output `CP/N`.

| Stage | P=1 cycles | P=2 cycles | P=4 cycles | Speedup P=2 / P=4 | Efficiency P=2 / P=4 |
| --- | ---: | ---: | ---: | --- | --- |
| Conv1 + tails | 225,797 | 112,910 | 56,462 | 2.000 / 3.999 | 99.99% / 99.98% |
| Pool1 | 37,632 | 15,691 | 7,851 | 2.398 / 4.793 | 119.92% / 119.83% |
| Conv2 + tails | 3,612,677 | 1,806,350 | 903,182 | 2.000 / 4.000 | 100.00% / 100.00% |
| Pool2 + tails | 18,818 | 7,853 | 3,933 | 2.396 / 4.785 | 119.81% / 119.62% |
| Main Linear + tails | 803,075 | 401,548 | 200,780 | 2.000 / 4.000 | 100.00% / 99.99% |
| Final Linear + tails | 2,583 | 1,302 | 786 | 1.984 / 3.286 | 99.19% / 82.16% |
| Scalar Softmax | 411 | 420 | 420 | 0.979 / 0.979 | 48.93% / 24.46% |
| Whole model | 4,701,797 | 2,346,486 | 1,173,628 | 2.00376 / 4.00621 | 100.188% / 100.155% |

Pooling's banked buffering overlaps traversal/read delivery that the retained P=1 scheduler handles less efficiently. Its 2×2 scalar reduction consumes four inputs plus one output clock: roughly five clocks/window/lane, versus six in P=1. This explains superlinear model scaling without changing arithmetic; see [scalar execution](parallel-scalar-execution.md) and [MaxPool.scala](../../src/main/scala/operators/MaxPool.scala), lines 20–43.

| Stage, logical outputs | Cycles/output P=1 / P=2 / P=4 | Accepted inputs / total lane-clocks P=2 / P=4 |
| --- | --- | --- |
| Conv1, 25,088 | 9.000 / 4.501 / 2.251 | 99.988% / 99.975% |
| Pool1, 6,272 | 6.000 / 2.502 / 1.252 | 79.944% / 79.888% |
| Conv2, 12,544 | 288.000 / 144.001 / 72.001 | 99.999% / 99.998% |
| Pool2, 3,136 | 6.001 / 2.504 / 1.254 | 79.868% / 79.736% |
| Main Linear, 128 | 6,274.023 / 3,137.094 / 1,568.594 | 49.983% / 49.981% |
| Final Linear, 10 | 258.300 / 130.200 / 78.600 | 49.155% / 40.712% |
| Softmax, 10 | 41.100 / 42.000 / 42.000 | one active scalar lane |

Linear's two-clock feature initiation interval makes ~50% accepted-input utilization near full scalar throughput ([Linear.scala](../../src/main/scala/operators/Linear.scala), lines 19–50), not evidence of memory starvation. Final Linear splits ten outputs 5/5 at P=2 and 3/3/2/2 at P=4; its load-balance ceiling is 83.33% at P=4 before pipeline overhead.

Conv stages take exactly `taps/P + 14` clocks at P>1; P=1 overhead is five clocks. Main Linear fits `ceil(128/P)*(2*3136+2)+12`; Final Linear fits `ceil(10/P)*(2*128+2)+12` at P=2/4. Pool1/2 fit `5*N/P + 11/13`. These are empirical decompositions, not separately measured startup/drain phases. Model clocks outside the seven stage intervals are 804/412/214, covering load/gather and interstage/test overhead. Saved counters do not split these further.

| Traffic | P=2 | P=4 |
| --- | ---: | ---: |
| Conv1 / Conv2 physical activation reads | 215,168 / 3,276,800 | same |
| Conv1 / Conv2 padding operands, no RAM read | 10,624 / 335,872 | same |
| Conv1 / Conv2 physical weight reads | 112,896 / 1,806,336 | 56,448 / 903,168 |
| Conv1 / Conv2 avoided weight reads through broadcast | 112,896 / 1,806,336 | 169,344 / 2,709,504 |
| Conv1 / Conv2 physical bias reads | 12,544 / 6,272 | 6,272 / 3,136 |
| Main / Final Linear physical activation reads | 200,704 / 640 | 100,352 / 384 |
| Main / Final Linear avoided activation reads | 200,704 / 640 | 301,056 / 896 |
| Pool1 / Pool2 conflicting accepted transactions | 12,544 / 6,272 | 6,272 / 3,136 |

Conv has zero measured parameter waits, activation conflicts, fabric backpressure, or result stalls. Distinct activations use concurrent banks; identical weights broadcast, saving 50%/75% of reads. Linear learns no broadcast benefit for weights: each neuron owns different parameters, with dedicated conflict-free ROMs; source implies 401,408/1,280 weight reads and 128/10 first-feature bias reads at both P values. These Linear parameter counts are inferred from acceptance, not instrumented parameter measurements.

Average physical activation bandwidth as a fraction of `P` reads/clock is 95.28%/95.27% for Conv1, 90.70%/90.70% for Conv2, and 24.99%/12.50% for Main Linear. Padding and broadcast explain the gaps. Stage-average write demand `N/(P*C)` is only ~11.1% for Conv1, 0.347% for Conv2, 20% for pools, and 0.016% for Main Linear. Burst handling still matters despite low average writes.

Pool2 at P=4 records one read-backpressure clock; every other listed stage has zero read/write backpressure. All stages have zero final-chain result stalls. Conv activation-supply waits are 18/36 lane-clocks per stage; Main/Final Linear 14/28 each. These overlapping lane-clock counters include startup and cannot be added into a cycle-loss total. P=1 fabric/parameter zeros are unavailable diagnostics. Queue occupancy/high-water marks and separate head-blocking time were **not recorded**; zero backpressure does not prove queues can be removed.

## 3. Hierarchical resource attribution

Values below come directly from R1/R2/R4 `route_hierarchy.rpt`; each cell is **LUT / FF / BRAM / DSP**. Parent rows include children. Vivado warns that cross-hierarchy LUT combining can make child sums exceed parents; these are attribution views, not additive accounting.

| Hierarchy | P=1 | P=2 | P=4 |
| --- | --- | --- | --- |
| Activation handler / fabric | 174 / 60 / 16 / 0 | 735 / 437 / 16 / 0 | 2,395 / 849 / 16 / 0 |
| Conv1 stage, including parameters/control | 127 / 104 / 1 / 4 | 658 / 528 / 2 / 8 | 1,429 / 1,018 / 4 / 16 |
| Conv2 stage, including parameters/control | 125 / 103 / 8.5 / 4 | 501 / 455 / 9 / 8 | 1,358 / 1,029 / 10 / 16 |
| Pool1 stage | not shown | 223 / 256 / 0 / 0 | 499 / 480 / 0 / 0 |
| Pool2 stage + tails | not shown | 310 / 275 / 0 / 4 | 582 / 519 / 0 / 8 |
| Main Linear stage | 150 / 258 / 104.5 / 4 | 436 / 1,383 / 113 / 8 | 714 / 583 / 130 / 16 |
| Final Linear stage | 59 / 52 / 1 / 4 | 247 / 229 / 2 / 8 | 493 / 417 / 4 / 16 |
| Softmax stage | 321 / 209 / 0 / 0 | 421 / 310 / 0 / 0 | 398 / 312 / 0 / 0 |
| UART bridge | 87 / 117 / 0 / 0 | 104 / 136 / 0 / 0 | 150 / 173 / 0 / 0 |
| Shared P=1 window controller | 265 / 96 / 0 / 1 | absent | absent |

The resource growth is not simply MAC replication:

- **Datapaths/tails:** each Conv or Linear lane chain uses four DSPs: two in the scalar core and two in requantization. Pool2's tail adds two DSPs/lane. Consequently P>1 uses exactly `18P` DSPs through P=4. P=1 adds one DSP in its shared window controller. Conv1's individual lane chains are 77–78 LUT/111 FF at P=2, 114–117 LUT/111 FF at P=4; Conv2's are 65 LUT/71 FF versus 112–115 LUT/109 FF. Replicated arithmetic is essential to this implementation; varying mapped LUT/FF cost also reflects synthesis specialization/combining.
- **Shared fabric:** P=2→4 adds **1,660 LUT/412 FF**, with no extra BRAM. This accounts for 36.9% of the total 4,498-LUT increase. Its local `(fabric)` row grows 283→816 LUT; mapped activation-bank hierarchy contains much of the remaining selection logic. Do not interpret bank-local LUTs as extra stored tensor bits.
- **Dispatch/response ordering:** summing the seven reported dispatcher parent rows gives 558→1,038 LUT and 417→781 FF. This is a nested subtotal within the stage rows. Metadata FIFOs, operand FIFOs, reservations and response acceptance belong here; the abbreviated hierarchy cannot separately price every FIFO.
- **Conv parameters/controllers:** the two `convDelivery` parents total 329→920 LUT, 110→220 FF, 11→14 BRAM. Their local non-ROM rows total 126→258 LUT and 106→204 FF. Remaining cost includes ROM mapping/selection; flattened boundaries prevent exact arbitration-versus-ROM-output-routing allocation.
- **Traversal/completion/results:** each stage owns P traversals, two-entry addressed result FIFOs, position/count state, and a registered write packet ([BankedExecutionStage.scala](../../src/main/scala/generator/BankedExecutionStage.scala), lines 43–60, 71–104, 136–177). Per-stage local rows include packet/completion logic but not all optimized traversal cells. Output traversal separately grows 70/51→170/82 LUT/FF. No exact standalone total for lane dispatch versus traversal versus completion is available.

Fabric read arbitration expands over banks × four slots × lanes, and result assembly routes bank responses back to slots/lanes: structurally quadratic in P at fixed fabric depth. Conv uses pairwise lane-address comparisons and per-bank arbitration ([ConvParameterBanks.scala](../../src/main/scala/generator/ConvParameterBanks.scala), lines 103–135). Dispatcher metadata depth is `max(4,2P)`, with P-wide entries, so that logical metadata storage also grows quadratically. **Production fabric depth remains four**, explicitly overridden in [BankedModelExecutor.scala](../../src/main/scala/generator/BankedModelExecutor.scala):43–45; applying the fabric's default `2P` depth would overestimate growth.

Total LUT growth is 2.326×/5.146× relative to P=1; performance/LUT falls to 86.1%/77.8% of P=1. P=2→4 FF growth is only 35.0%, despite doubling lanes: Main Linear falls **1,383→583 FF**, offsetting growth elsewhere. Its P=2 `LaneLinear` local rows each contain 562 FF already in `synth_hierarchy.rpt`; this anomaly predates placement, so it cannot all be blamed on `phys_opt_design`. Whole-design synthesis→route FF changes are only +21/+30/+46 at P=1/2/4. Source has small feeder counters, not an explicit 562-register buffer. The initial P=2 critical report also exposes a 559-load parameter-address enable. This supports investigating synthesized feeder/control replication and memory lowering, but the saved hierarchy/logs do **not** establish an exact cell-level explanation or removable FF count. A checkpoint cell/property query is the missing evidence.

## 4. Activation and parameter memory efficiency

structure.json (`build/parallel-conv/structure.json`; historical path) establishes invariant capacity: **25,088 INT8 entries per activation buffer**, two buffers (401,408 logical bits), **421,408 INT8 weights + 234 INT32 biases** (3,378,752 learned bits). ROM instance counts 8/16/32 reflect genuine partitioning; no complete tensor or parameter set is copied per lane. Conv partitions whole output-channel kernels; Linear partitions neurons.

| Storage | Logical partition depth P=1 / P=2 / P=4 | Routed BRAM P=1 / P=2 / P=4 |
| --- | --- | --- |
| Activations, per buffer | 25,088 / 12,544 / 6,272 per bank | 16 / 16 / 16, both buffers |
| Conv1 weights; biases | 288;32 / 144;16 / 72;8 | 1 / 2 / 4 |
| Conv2 weights; biases | 18,432;64 / 9,216;32 / 4,608;16 | 8.5 / 9 / 10 |
| Main Linear weights; biases | 401,408;128 / 200,704;64 / 100,352;32 | 104.5 / 113 / 130 |
| Final Linear weights; biases | 1,280;10 / 640;5 / 384 or 256;3 or 2 | 1 / 2 / 4 |

Main Linear weight BRAM alone is **104/112/128 tiles**; its growth contributes 24 of the 33 additional tiles, or 25.5 including biases. All parameter BRAM totals are 115/126/148. Logical learned bits / allocated 36,864-bit capacity falls **79.70%→72.74%→61.93%**; activation bit utilization stays **68.06%**. These ratios include parity/shape waste; they do not imply all unused bits are independently addressable payload.

The physical growth is partition granularity and mapping, not increased learned parameters. [ParameterMemory.v](../../src/main/resources/ParameterMemory.v):13 explicitly forces block RAM even for tiny partitions. At P=4 all 16 bias ROMs occupy RAMB18s despite containing only 7,488 useful bits altogether. Together with the small Conv1 and Final Linear weight ROMs, these occupy 12 tile equivalents for 20,032 useful bits. Switching their implementation could recover BRAM at the expense of LUTs/routing; 12 is an allocation upper bound, not a promised net saving.

Main Linear dominates BRAM and has additional depth/width rounding. Neither that waste nor tiny-ROM block allocation is mathematically unavoidable at unchanged logical capacity; preserving P independent reads and one-clock response latency constrains alternative packing. Do not assume parameter merging preserves bandwidth. Current Conv broadcast already reduces traffic without parameter response queues; Linear has dedicated feeders. Activation data currently passes through fabric response registers, per-lane operand FIFOs, result FIFOs, write packets and fabric write slots. They serve reservation, independent stalls and physical commit, rather than additional tensor copies. Their occupancy evidence is insufficient to call any one buffer redundant.

## 5. Routed critical paths

Exact endpoints below omit the common `network/executor/` prefix. Evidence: R1/R2/R4 `critical_paths.rpt`, first setup path; logic delay includes launch-cell propagation.

| P | Startpoint → endpoint | Logic / routing / total, ns | Levels | Function/source |
| ---: | --- | --- | ---: | --- |
| 1 | `handler/memoryA/ram_reg_0_6/CLKBWRCLK` → `stage_3/maxPool/maximum_reg[0]/CE` | 3.558 / 5.521 / 9.079 | 5 | activation return/hold selection into scalar maximum compare/enable; `MemoryHandler.scala`, `MaxPool.scala` |
| 2 | `banked/fabric/writeHead_reg[1]/C` → `banked/fabric/writes_2_data_1_reg[2]/CE` | 2.093 / 6.726 / 8.819 | 8 | queued bank selection → physical write retirement → full-queue replacement/enqueue enable; `BankedActivationMemory.scala`:174–229 |
| 4 | `banked/stage_2/dispatcher/metadata/deq_ptr_value_reg[1]/C` → `banked/stage_2/traversal_2/windows/ic_reg[2]/R` | 2.046 / 7.329 / 9.375 | 11 | metadata RAM read → response acceptance → fabric slot reuse/read-ready → reservation → window-boundary clear |

The P=4 source chain is [BankedReadDispatcher.scala](../../src/main/scala/generator/BankedReadDispatcher.scala):32–75, [BankedActivationMemory.scala](../../src/main/scala/memory/BankedActivationMemory.scala):68–75, executor stage selection, and [ConvLaneTraversal.scala](../../src/main/scala/control/ConvLaneTraversal.scala):62–76. Its FDRE `/R` is a **synchronous** input-channel clear, not an unconstrained asynchronous-reset path.

Routing accounts for 60.8%/76.3%/78.2% of these paths. P=2's data path includes fanout 112 on `writeHead`, 49 on a candidate net, and 47 at the final enable. P=4 includes metadata pointer fanout 19, fabric-ready 49, and reservation-related 40. Clock fanout is separate and must not be counted as data fanout. Worst paths differ between P values; this is not evidence that one identical path monotonically worsens. It does show shared control replacing scalar arithmetic as the limiting cone.

Placement logs add physical evidence: estimated East congestion region grows from global/short 1×1/1×1 at P=1 and 1×1/2×2 at P=2 to 8×8/8×8 at P=4; South short congestion becomes 4×4. These are region sizes, not utilization percentages or a final routed congestion score. No saved detailed routed congestion/fanout distribution establishes causality by itself.

The initial P=4 route's Conv parameter broadcast path had 9.586 ns delay and WNS +0.029. Existing precomparison/one-hot selection moved the final bottleneck away, improving WNS to +0.120 without changing cycles (parameter trace equivalence (`build/parallel-conv/parameter-trace-comparison.json`; historical path), initial `mnist-route/p4/reports/critical_paths.rpt`). Avoid repeating that completed optimization as a new opportunity.

Routed summaries show TNS/THS/TPWS zero, no failing setup/hold/pulse endpoints, WHS +0.051/+0.035/+0.037, pulse margins +4.500/+3.750/+3.750 ns, fully routed nets, and no unconstrained internal endpoints. RESET/UART delays remain unspecified; configuration-voltage and RAM/DSP/reset-control advisories remain. P=1 lacks the later clock-interaction/exception report set. The acceptance record (`build/parallel-conv/acceptance.json`; historical path) and saved DRC/methodology/CDC reports support internal timing acceptance, not external timing or board validation. P=4 is an actual pass with a timing risk for expansion, not a failure. No frequency increase is assumed.

## 6. P=8/16 feasibility projections

These are scenarios, **not measurements or fit guarantees**. Retain the model, 10 ns clock, scalar arithmetic, four fabric transactions and current partitioning.

| Quantity | P=8 projection | P=16 projection | Assumption |
| --- | ---: | ---: | --- |
| Optimistic model cycles | ~587,300 | ~294,000 | stage formulas in §2; retain 214 other clocks; no new contention |
| Latency at 100 MHz | ~5.87 ms | ~2.94 ms | requires a successful route |
| LUT, two illustrative models | 17,204–19,979 | 35,196–54,621 | models below; not bounds |
| FF, two illustrative models | 8,501–11,194 | 14,309–22,388 | P=2→4 slope versus P=4 FF/lane |
| BRAM, mapping scenario | ~176 | ~194 | weight granularity model below |
| DSP | ~144 | up to 288 | 18P; pruning six empty final-Linear chains could reduce P=16 to 264 |

LUT model A extends the P=2→4 whole-design increment: `8208 + 2249*(P-4)`. Model B fits fabric `115.625P² + 136.25P` through its P=2/4 points, and linearly extends the remaining design (`1419P + 137`). Both merely expose sensitivity to shared quadratic routing. FF models are especially uncertain because of the P=2 feeder anomaly.

For BRAM, assume Main Linear weights remain at 128 tiles as per-lane depths halve to 50,176/25,088, Conv2 weights remain at eight, activations remain at 16, and all small ROMs retain their current minimum primitive allocation. Then total is `152 + 2P + min(P,10)` = 176/194. Dual-port packing, synthesis choices, or bank granularity may alter this; no P=8/16 primitive mapping is verified. Blindly extending the observed +11 tiles per additional lane instead gives 208/340, illustrating why a linear BRAM forecast is unsafe.

Routed device reports provide 134,600 physical LUTs and 269,200 FFs, with 800 LUT/1,600 FF unavailable in the routed scope (133,800/267,600 available), **365 BRAM tiles and 740 DSPs**. Against routed availability, the illustrative projections use ~13–15%/~26–41% LUT, ~3–4%/~5–8% FF, ~48%/~53% BRAM, and ~19%/up to39% DSP at P=8/16. The blind BRAM trend reaches 93% at P=16. Capacity plausibly permits both configurations; these percentages do not establish routability or 100 MHz closure.

Higher-P performance risks:

- Conv2's 196-position output-channel plane is divisible by four but not eight/sixteen. Channel-crossing groups lose the alignment behind present perfect weight broadcasts and can collide in activation banks. Pool stride-two requests also concentrate simultaneous traffic into subsets of the low-bit banks. Four transaction slots can hide some serialization, not unlimited conflicts.
- Final Linear's ten neurons have only 62.5% load-balance efficiency at either P=8 (two-output longest lane) or P=16 (six empty lanes). Main Linear's 128 outputs divide evenly. Conv1/Conv2 total outputs divide evenly, but this alone does not ensure conflict-free delivery.
- Scalar Softmax remains ~420 clocks: ~0.072%/~0.143% of optimistic total cycles. It eventually imposes a serial floor, but is not the practical P=8/16 limiter. Shared metadata/readiness and address routing already limit timing at P=4.
- Quadratic fabric/Conv selection and P-wide, depth-2P stage metadata increase connectivity despite modest global resource percentages. No justified WNS extrapolation is available. P=8 structural checks and foundation P=16 elaboration do not establish full-model protocol, numeric, or routed acceptance.

## 7. Ranked optimization opportunities

Benefits below are hypotheses to test, not measured savings. Preserve scalar arithmetic and model-independent behavior.

| Rank | Opportunity and evidence | Expected resource/timing benefit | Correctness risk / complexity | P=1 / higher-P relevance |
| ---: | --- | --- | --- | --- |
| 1 | Shorten response-consume → slot-reuse → request-reservation dependency; simplify queued address/enable selection (§5) | Highest direct timing benefit; target shared fabric's 2,395 LUT and 849 FF, not a claim all are removable | Medium–high / medium; preserve reservations, simultaneous retire/refill and commit barriers | Banked-only; prerequisite for credible P=8 |
| 2 | Audit duplicated metadata/payload buffering and widths across seven stage dispatchers/results (§3–4); measure occupancy before sizing | Potential LUTRAM/FF/routing reduction; 1,038 dispatcher LUT and 781 FF at P=4 are the measured scope | Medium–high / medium; independent stalls and reset make buffers semantically necessary | P=1 can remain unchanged; depth-2P metadata particularly relevant at P=16 |
| 3 | Explain Main Linear's P=2 synthesized feeder/control FF anomaly with checkpoint cell ownership/properties | Could recover disproportionate control FFs/fanout; amount unknown; do not remove arithmetic registers speculatively | Low investigation risk, medium change risk / low–medium | Check scalar mapping too; improves forecasting confidence |
| 4 | Improve parameter physical packing, beginning with tiny forced-block ROMs; separately inspect large Linear depth mapping | Largest clear BRAM opportunity: 12 P=4 tiles in tiny ROMs; Main Linear weights allocate 128 tiles | Medium / medium; synchronous latency/read bandwidth must match, LUT/timing tradeoff possible | Could benefit all P; increasingly relevant to bank fragmentation |
| 5 | Share inactive-stage generic dispatch/control only if detailed mapping demonstrates enough benefit | Potential broader area savings, but new selection/fanout may hurt the already-critical shared path | High / high | Banked benefit uncertain; defer major architecture change |

Cross-transaction coalescing or out-of-order/per-lane response delivery is not the first step: current Conv has no activation conflicts or supply bottleneck, and existing parameter broadcast works well. Likewise, scalar Softmax or MAC redesign has little demonstrated practical benefit for this MNIST scaling problem.

## 8. Recommended next implementation milestone

Make a **P=4 shared-control timing/area milestone** before increasing lane count. First extract checkpoint cell attribution for the FF anomaly and detailed arbitration/buffer costs, plus verification-only occupancy measurements. Then select one small response/readiness or address-selection change with a measured target. Preserve the 10 ns XDC, P=1 hardware/cycles, parameter identities, one-clock ROM contract, independent lane stalls and physical completion barrier.

Require unchanged exact saved-vector results, explained cycle/traffic equivalence or deltas, conflict/reset/backpressure coverage, and matching routed hierarchy/setup/hold/constraint checks showing improved margin without disproportionate area growth. P=8 should follow with full-model functional and routed acceptance and measured channel-crossing conflicts. Proceed to P=16 only after that evidence establishes its bandwidth and routing headroom. This audit leaves those implementation decisions and runs outstanding by design.
