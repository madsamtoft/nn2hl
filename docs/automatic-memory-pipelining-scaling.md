# Automatic memory pipelining scaling: MNIST P=32 and P=64

Investigation date: 2026-10-31. Runs are stopped and evidence is preserved.
**Standard 100 MHz timing closure was not established at either P=32 or P=64.**

## Finding

P=32 does not complete the standard build with either pipeline setting. Both
fail Vivado synthesis on depth-one convolution-window memories, before placement
or routing. Neither result establishes a routed timing violation, FPGA resource
overflow, or timing closure. Numerical P=32 results pass exactly; pipelining adds
315 execution cycles (+0.2056%). Pipelined P=64 passes exact simulation at
79,915 cycles but fails synthesis on a constant-false assertion for an unused
convolution lane. The disabled P=64 generator failed at the default 4 GiB heap.
An 8 GiB retry was intentionally stopped with a nearly full heap and repeated
full collections, without emitting RTL.

## Preserved evidence and configuration

Evidence root: [`build/automatic-memory-pipeline/scaling-20261031T164746Z/`](../build/automatic-memory-pipeline/scaling-20261031T164746Z/).
Each of `p32-0`, `p32-1`, `p64-0`, `p64-1` isolates one configuration.
The suffix is the `PIPELINING` value. Subdirectories contain board RTL, simulation
outputs, and the persistent Vivado project with its original logs and run products.
The existing simulation directory was moved into `preexisting-model-simulation`
before testing, preserving it rather than overwriting it. Prior FPGA runs remain
in their original locations.

The source revision is `951f05129c2bab9176f0794971605197637d1064` plus the existing
uncommitted automatic-pipelining implementation. `source.diff`, `git-status.txt`,
`untracked-source/`, and `source-hashes.json` record that working-tree state.
`input-hashes.json` records all model/parameter/reference input identities.
No hardware, algorithm, model, saved reference, or clock constraint was edited.

Common settings: `MODEL=mnist` (`mnist_int8`), scalar banks (`DUALPORT=false`),
`ShengtengMiniTop`, `xc7a200tfbv484-2`, 50 MHz input and the production PLL-generated
100 MHz domain, 115200 baud, requantize precision 32 and Softmax precision 24.
Vivado is 2026.1 build 6511674; the standard Makefile project flow uses two
supervisor/synthesis/implementation threads, Implementation Defaults, and the
existing pre-route physical optimization. No extra post-route physical optimization
was run. Project settings and generated hooks retain the effective constraints.

Generation uses `make compile-model`; functional measurements use
`make test-model MODEL=mnist PARALLELISM=<P> PIPELINING=<0|1>` and the existing
`nn2hl.profile=true` stage diagnostics. FPGA builds use `make fpga-build` with
`FPGA_RTL_DIR=<configuration>/rtl` and `FPGA_BUILD_ROOT=<configuration>/vivado`.
Commands and exits are recorded in `runs.json` and the evidence scripts/logs;
`final-status.json` records the final status of all four configurations. The
original drivers were retired to avoid retrying failed builds. After the user
interruption, only the incomplete P=64 enabled simulation was restarted, with its
previous log retained as `test-model-interrupted.log`. No FPGA build was retried.
Profiling is enabled only in simulation, not in board RTL.
P=32 simulations use one native compiler job; P=64 uses four. This changes host
compilation concurrency, not circuit parallelism. Tools are Verilator 5.044,
Chisel 3.6.1, ChiselTest 0.6.2, and Java 17.0.18.

The host has 8 GiB RAM. Vivado's existing container has approximately 6.2 GB
physical memory and 8.6 GB swap. P=64 disabled generation exhausted the default
4 GiB forked JVM heap in FIRRTL `InferTypes`. That failed attempt and its deliberately
canceled redundant simulation are preserved in `p64-0/attempt-4g/`. Subsequent P=64
attempts use `_JAVA_OPTIONS=-Xmx8G`, with no source edits. Elaboration was temporarily
paused while P=32 synthesis finished to reduce simultaneous host memory pressure.
Runtime memory observations are recorded in `runtime-memory.txt`. The larger-heap
disabled retry was deliberately stopped after over 20 minutes elapsed (including
the pause), with nearly all old-generation heap occupied and repeated full
collections; `heap-8g*.txt` and `attempt-8g-status.txt` preserve the evidence.
It did not finish with an OOM exception, and no P=64 disabled Vivado run was
possible without RTL. No baseline cycles are estimated.

## Comparison

P=16 entries are historical routed results from
[automatic-memory-pipelining.md](automatic-memory-pipelining.md), not fresh runs.
Resource counts in that row are routed counts. A dash means unavailable, never zero.

| P | Pipelining | Execution cycles | Routed WNS | LUTs | FFs | BRAM tiles | DSP | Result |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 16 | Off | 305,161 | −0.019 ns | 52,572 | 20,792 | 165 | 280 | Historical timing fail |
| 16 | On | 305,714 | +0.085 ns | 47,945 | 22,554 | 165 | 280 | Historical pass |
| 32 | Off | 153,223 | — | — | — | — | — | Synthesis failure |
| 32 | On | 153,538 | — | — | — | — | — | Synthesis failure |
| 64 | Off | Unmeasured | — | — | — | — | — | Generation OOM; larger-heap retry canceled |
| 64 | On | 79,915 | — | — | — | — | — | Synthesis assertion failure |

## Automatic selection

Board `rtl/memory-pipeline.json` sidecars and elaboration logs record the actual
selection. There is one implemented extra boundary, regardless of how large the
structural score becomes. Four request slots and capacity 25,088 apply throughout.

| P | Flag | Banks per buffer | Estimated score | Added stages / read cycles | Boundary |
|---|---:|---:|---:|---:|---|
| 32 | 0 | 32 | 16 | 0 / 0 | None |
| 32 | 1 | 32 | 16 | 1 / 1 | Bank eligibility |
| 64 | 0 | 64 | 18 | 0 / 0 | None |
| 64 | 1 | 64 | 18 | 1 / 1 | Bank eligibility |

Request acceptance captures addresses and needed masks in existing slots.
Enabled preparation registers each port/slot's eligibility, selected address,
and duplicate broadcast mask from those registered requests. Circular slot
arbitration and physical issue remain after that cut. The existing synchronous
RAM response path is unchanged. No second automatic stage is selected at P=64.
The score is not measured physical logic depth.

Pre-optimization candidate storage including prepared bits is
`P*4*(1+15+P)+4`: 2,052 bits at P=16, 6,148 at P=32, and 20,484 at P=64.
The broadcast-mask contribution scales quadratically. These are source-derived
register-bit counts, not measured FF utilization or evidence of excessive routed
area. Synthesis can trim state. Actual P=32/P=64 utilization remains unavailable
until synthesis succeeds.

## Numerical verification and execution

Tests use the preserved integer one-vector cohort, including exact output,
lane-mask and final-packet checks and strict manifest validation. Manifest SHA256:
`80a07ba85da0fcf0ed5e93636df1b2d7cc2346363ee140dbb30318ef34fe2593`.
This is a saved random quantized input, not an MNIST accuracy evaluation.

P=32 off/on both pass `top.ModelTopTest`, one test and one vector each.
Execution cycles freeze at internal completion before output drain. Transaction
cycles include input transfer, output drain, and initial setup; they are
153,257 off and 153,573 on. These are simulations, not physical UART measurements.

| Stage | P32 off cycles | P32 on cycles | Increase | Physical activation reads, both | Read stalls off/on | Write stalls, both |
|---|---:|---:|---:|---:|---:|---:|
| Conv1 | 12,582 | 12,584 | 2 | 784 | 0 / 0 | 11,613 |
| Pool1 | 992 | 1,188 | 196 | 25,088 | 195 / 390 | 0 |
| Conv2 | 113,270 | 113,286 | 16 | 6,272 | 0 / 0 | 0 |
| Pool2 | 574 | 672 | 98 | 12,544 | 166 / 263 | 0 |
| Linear1 | 25,108 | 25,109 | 1 | 12,544 | 0 / 0 | 0 |
| Linear2 | 270 | 271 | 1 | 128 | 0 / 0 | 0 |
| Softmax | 420 | 421 | 1 | 30 | 0 / 0 | 0 |

Seven transition cycles account for execution cycles beyond stage sums.
P=32 physical reads total 57,390; read stalls total 361 off and 653 on;
write stalls remain 11,613. Pooling contributes 294 of the 315 added cycles.
Effective aggregate activation throughput is 0.374552 reads/execution-cycle off
and 0.373784 on. This includes compute and write time; it is not peak bandwidth.
All 32 lanes show activity in the first five stages; Linear2 uses ten and
Softmax one. Physical read counts and lane activity are unchanged by the flag.

Existing diagnostics do not measure instantaneous outstanding-read occupancy,
per-candidate valid duty cycle, or isolated fill/drain cycles. The configured
limits are four fabric request slots and eight operand reservations; those are
bounds, not observed occupancies. Added stage cycles include exposed latency,
queue effects and control dependencies and cannot be labeled pure fill/drain.
The earlier saturated four-bank throughput test does not establish saturated
P=32/P=64 throughput. Stage read counts and exact completion show progress, but
are insufficient to prove each preparation register's utilization or sustained
one-issue-per-bank/cycle at these sizes.

### P=64 functional and performance result

Pipelined P=64 also passes one exact saved-vector test. Its execution count is
**79,915** and transaction count is **79,938**. No disabled count was obtained:
the 4 GiB board generation failed and the 8 GiB retry was stopped under heap
pressure. P=64 disabled numerical verification is therefore **unverified**.
The interrupted enabled simulation contributed no result; its successful restart
is the source of the measurements below.

| Stage | P64 on cycles | Physical reads | Read stalls | Write stalls | Active lanes |
|---|---:|---:|---:|---:|---:|
| Conv1 | 8,089 | 784 | 0 | 0 | 32 |
| Pool1 | 670 | 25,088 | 263 | 0 | 64 |
| Conv2 | 57,588 | 6,272 | 0 | 0 | 64 |
| Pool2 | 308 | 12,544 | 96 | 0 | 64 |
| Linear1 | 12,561 | 6,272 | 0 | 0 | 64 |
| Linear2 | 271 | 128 | 0 | 0 | 10 |
| Softmax | 421 | 30 | 0 | 0 | 1 |

There are seven additional controller transition cycles. Totals are 51,118
physical activation reads, 359 read-stall cycles, zero write-stall cycles, and
588 conflicting request events. Aggregate effective read throughput is
51,118/79,915 = **0.639655 reads/execution-cycle**. This is a workload-average
aggregate, not saturated per-bank throughput. Increasing enabled P=32 to enabled
P=64 improves simulated execution by **1.9213x**, with fewer physical reads in
Linear1 and no measured write stalls. That comparison changes P, so it is not
a measure of pipelining overhead. Only 32 of 64 Conv1 lanes show activity; Linear2
and Softmax retain their small active-lane counts.

Pipelining overhead rises from the historical P=16 value of 0.181% to measured
P=32 0.206%. Without a completed P=64 disabled measurement, no further overhead
trend or P=64 fill/drain penalty can be established. Exact enabled P=64 completion
shows that the selected single boundary operates functionally at this geometry;
it does not establish physical scalability or sustained saturated throughput.

## Synthesis and timing limitations

Both P=32 builds terminate with 33 synthesis errors and zero critical warnings.
The first 32 errors are `Synth 8-2913` for `ram_64_reg` through `ram_95_reg`;
the final error is the synthesis command failure. Preceding diagnostics include
`Synth 8-4767` (one-word/constant-address RAM fallback) and `Synth 8-4557`
(cannot dissolve RAM because of more than one write). Complete worker logs:
`<configuration>/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log`.
`failure-excerpt.txt` preserves compact diagnostics. Root `fpga-build` exits 2.

The errors map through generated source annotations to
[`ConvWindowStorage.scala`](../src/main/scala/memory/ConvWindowStorage.scala),
where each kernel-row-slot/lane instantiates
`SyncReadMem(inChannels * ceil(width / lanes), ...)`.
Conv1 has width 28 and one input channel, giving depth one at P=32 and P=64
(depth two at P=16). In P=32 RTL, the rejected `ram_64` through `ram_95` form the
third kernel-row slot's 32 banks. The common geometry is a concrete synthesis
scaling blocker, independent of the activation-memory eligibility boundary.
The reported dual-port-template error does not mean `DUALPORT=true` was selected;
it concerns inferred window storage in both scalar-bank builds.

No P=32 or P=64 placement or routing ran. Routed WNS/TNS, WHS/THS, worst setup path and
endpoint, logic levels, logic/routing delay, routed utilization, route status,
congestion and unconstrained-endpoint counts are all unavailable. There is no
completed synthesis utilization report either. The three Vivado attempts are synthesis failures,
not placement failures, route failures, or negative-slack timing results. The
P=64 disabled case stops earlier at Chisel/FIRRTL generation.

### P=64 enabled: unused-lane assertion

The standard P=64 enabled build exits 2 after synthesis RTL elaboration fails.
The first error is **`Synth 8-6058: Synth Error: assertion failed`** at generated
`rtl/ShengtengMiniTop.sv:498962`. Seven `Synth 8-6156` hierarchy failures and the
final synthesis-command error bring the total to nine errors (zero critical
warnings). No synthesized checkpoint or utilization report was completed.

The source annotation maps to
[`BufferedConvStage.scala:83`](../src/main/scala/generator/BufferedConvStage.scala#L83):

```scala
when(core.io.out.fire) {
  assert(core.io.out.bits.laneValid(0) && count < (laneGroups * plane).U)
}
```

Conv1 has 32 output channels and P=64. Lanes 32–63 have `laneGroups == 0`,
so the count comparison simplifies to false. The reported line is lane 32's
`assert(1'h0)`, still guarded by output acceptance and reset in the emitted RTL.
Vivado rejects it during synthesis before eliminating the idle lane. The exact
RTL excerpt is preserved in `p64-1/assertion-rtl-excerpt.txt`; the complete source
and worker log remain beside it. This is not a runtime assertion failure:
exact-reference simulation passes, and those 32 unused Conv1 lanes report no
input/output activity for the saved vector. That simulation is not a formal
proof of unreachability under all schedules.

P=64 also elaborates depth-one Conv1 window memories, but synthesis stops first
at the assertion. The P=32 RAM-template failure must not be reported as an
observed P=64 synthesis error. Likewise, there is **no measured resource-capacity
failure**: neither LUT/DSP overflow nor routing congestion was reached.

| Configuration | Generation | Exact saved output | Synthesis | Placement / routing |
|---|---|---|---|---|
| P32 off | Pass | Pass | RAM-template failure | Not run |
| P32 on | Pass | Pass | RAM-template failure | Not run |
| P64 off | 4 GiB OOM; 8 GiB retry canceled | Unverified | Not run | Not run |
| P64 on | Pass with 8 GiB heap | Pass | Unused-lane assertion failure | Not run |

For all four rows, routed setup/hold slack and totals, worst path/endpoint,
physical logic levels and delay split, utilization, congestion, routing status,
and unconstrained endpoints are **unmeasured**, not zero. No build has a timing
acceptance receipt or bitstream. No device was programmed.

P=16's former request-address-to-BRAM path moved to write-head-to-BRAM arbitration
with pipelining, as documented previously. Without P=32/P=64 routed netlists,
this investigation cannot establish elimination of the original path, identify
a new critical path, measure physical selection depth or routing improvements,
or show that any particular pipeline stage is timing-critical.

## Recommendations

1. In a separate authorized hardware change, address the demonstrated depth-one
   convolution-window storage inference case while preserving synchronous-read,
   read-enable, write-mask and collision semantics. Verify it through elaboration,
   exact saved-reference simulation and standard synthesis at P=32/P=64 before
   pursuing further activation-memory timing changes. This investigation makes
   no such change.
2. In a separate change, explicitly handle convolution lanes with no assigned
   channels so generated hardware and verification monitors remain meaningful
   and synthesis-compatible. Preserve the invariant that such lanes cannot emit
   outputs; do not remove/disable assertions or relax verification to hide the
   failure. Cover P greater than output-channel count before rerunning synthesis.
3. Repeat standard placement/routing after synthesis succeeds. Use actual setup,
   hold, pulse-width, route, congestion and constraint-coverage evidence before
   choosing another pipeline cut. Existing P=16 write arbitration is a useful
   path to inspect, not proof of the high-P critical path.
4. Inspect the quadratic candidate broadcast-mask storage and fanout using
   synthesis/routed hierarchy and register utilization. Consider compact masks
   or spatially grouped candidates only if measured area/routing evidence warrants
   it; another read stage alone cannot solve the window-memory inference failure.
5. Restore sufficient compiler/runtime memory for the disabled P=64 case before
   attempting a complete latency-overhead comparison. The observed heap failure
   is not evidence of FPGA LUT, BRAM, DSP or routing exhaustion. Investigate the
   disabled elaboration working set separately from timing closure.
6. Retain pooling latency as a performance tradeoff. Any deeper pipeline or queue
   change should be justified against stage-level cycles and stalls. Direct
   request occupancy, preparation/issue and fill/drain traces would be needed
   for a stronger sustained-throughput claim; no production instrumentation was
   added in this investigation.

## Evidence integrity and limits

`final-integrity.json` confirms that every captured model, parameter, vector,
production source and constraint hash is unchanged. The tracked working-tree diff
is byte-identical to its initial snapshot. The investigation adds this report and
isolated evidence only; it does not change production RTL or selection strategy.

Three complete saved-model tests passed (one vector each). Three standard FPGA
builds were attempted and all failed synthesis. The fourth configuration could
not emit board RTL within the attempted compiler-memory limits. No placement,
routing, timing-closure optimization, bitstream generation or physical inference
was executed. Consequently this investigation establishes concrete pre-route
scaling blockers and enabled functional performance, while routed resource costs,
reliable 100 MHz closure, P=64 off/on latency overhead and high-P sustained peak
memory throughput remain unresolved.
