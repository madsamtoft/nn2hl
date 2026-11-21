# Buffered Conv snapshot handover (Phase 3A)

Baseline: `6d777aaff205a32fd767b7d0c52295c0bd758d2e`. Scope: producer
handover control only. Measurements below use unchanged saved integer references;
no training, reference generation, constraint changes or device programming.

The focused control change reduces the measured same-row initiation interval
from **11 to 10 clocks**. SIMPLE_MNIST saves **675 cycles at P=8/16/32**;
P=1/2/4 and all full-MNIST totals are unchanged. Exact-reference tests and
profiling controls pass. The matching P=8 routed design meets 100 MHz with
**+0.320 ns WNS**, +2 LUTs / +9 FFs and unchanged BRAM/DSP usage.

## Original schedule and cause

`BufferedConvControl` issues T local requests in `snapshotRequest` and captures
responses one clock later. Its final request resets the traversal counters and
enters `snapshotDrain`; final capture publishes `prepared(responseEntry)`, toggles
`prepareEntry` and advances producer coordinates. Originally it unconditionally
entered `waitFree`. Only on the following edge could `!prepared(prepareEntry)`
select `snapshotRequest` (same row) or `checkRows` (new row).

Consumer ownership clears only on `io.valid && io.advance` at the final tap of
the final output-channel group. That edge also toggles `replayEntry` and advances
consumer position. The unchanged stage aggregates all required lane acceptances;
partial acceptance cannot release ownership. The snapshot register, rather than
the row cache, supplies replay, so completed capture permits later row eviction.

Clock numbers below describe active cycles, with changes committed at their
closing edge. A is the first entry and B the alternate entry; one group accepts
all nine taps without stalls.

```text
Clock             1..9     10       11       12..19    20      21     22
Original producer issue A  finish A wait B   issue B   last B  finish B wait A
Original consumer idle    idle     A tap 0  A taps1..8 wait B  wait B B tap 0

Clock             1..9     10       11..19             20       21
Optimized producer issue A finish A issue B           finish B issue A
Optimized consumer idle    idle     A taps0..8         wait B   B tap 0
```

The extra producer free-entry check is distinct from the ten clocks of actual
preparation. The consumer has two empty cycles between nine-clock replays in the
original schedule and one in the optimized schedule. That remaining cycle is
caused by preparation latency. Row checks/refills and transitions are separate
work. With slower replay, ownership waiting dominates and preparation is hidden;
the redundant state need not affect end-to-end throughput.

## Minimal change and ownership

Only `src/main/scala/control/BufferedConvControl.scala` changes production RTL.
On final capture, inspect **registered** `prepared(!prepareEntry)`. If already
free, select the next preparation state immediately; otherwise retain `waitFree`.
The row-boundary decision uses the old `ox == outputWidth-1`, corresponding to
next cycle's updated `ox == 0`. Final-window completion remains unchanged.

No early issue occurs during final capture. The first new read is enabled by
registered `state` after that edge; addresses use registered producer coordinates
and traversal. There is no forwarding of final acceptance into this decision.
If the alternate entry is released on the capture edge itself, its old ready bit
is still set and the registered wait remains. This deliberately preserves the
MAC-ready timing cut. A stalled replay keeps its entry occupied, and an already
published next entry is immutable until consumed. No speculative writes occur.

Storage, snapshot count/capacity, synchronous RAM pipeline, refill algorithm,
parameter banks, arithmetic, lane mapping, queues, commit barriers and external
interfaces are unchanged. No production observation ports or counters are added.

## Controller measurements and coverage

The test-only `ConvOverlapHarness` adds issue/index/entry/wait-state observations.
`model.ParallelConvSpec` checks signed operand identity, tap/position order,
entry reuse strictly after accepted release, preparation completion latency and
same-row initiation interval. The controlled geometry is one input channel,
eight output channels, 3×8 input, 3×3 kernel, no padding, P=8: six same-row
windows with all rows resident before the first snapshot.

| Observation | Original measured | Optimized measured |
| --- | --- | --- |
| Preparation starts | 9,20,31,42,53,64 | 9,19,29,39,49,59 |
| Final capture | 18,29,40,51,62,73 | 18,28,38,48,58,68 |
| First replay offer | 19,30,41,52,63,74 | 19,29,39,49,59,69 |
| Final accepted replay / release | 27,38,49,60,71,82 | 27,37,47,57,67,77 |
| Producer initiation interval | 11 | 10 |
| `waitFree` clocks | 5 | 0 |
| Preparation occupancy | 10 | 10 |

With acceptance every second clock, starts change from `9,20,38,56,74,92` to
`9,19,38,56,74,92`; releases remain `36,54,72,90,108,126` and both versions
spend 33 clocks in ownership waiting. With acceptance every tenth clock, both
spend 313 clocks waiting and release at `100,190,280,370,460,550`. Thus removing
an unnecessary early check does not remove necessary backpressure.

The complete focused buffered Conv suite passed all **52 cases** in 13m08s
(Verilator selected for backend-aware cases; the schedule harness uses Treadle).
Production `sbt compile` passed. No full Scala CI sweep was run.

Additional schedules cover a final capture coincident with final replay
acceptance, reset after a release, and a complete fresh restart. Existing tests
retain reset during initial preparation, pending local response during overlap,
both entries occupied, final capture and first replay; uneven lane acceptance;
row-refill stalls; padding/stride; small tensors; large reductions and partial
channel groups. Each accepted operand/result remains checked exactly.

## Saved SIMPLE_MNIST comparison

Existing saved integer vector 000, strict provenance, Verilator, verification
and profiling enabled, scalar activation banks, unchanged default precision and
chaining. Every configuration passed exact outputs, lengths, masks and last.

| P | Phase 2 total | New total | Phase 2 Conv | New Conv | Saved | Total reduction | Conv reads | R/W stalls |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 156,862 | 156,862 | 48,677 | 48,677 | 0 | 0.00% | n/a | n/a |
| 2 | 78,514 | 78,514 | 24,410 | 24,410 | 0 | 0.00% | 784 | 0/0 |
| 4 | 44,841 | 44,841 | 12,373 | 12,373 | 0 | 0.00% | 784 | 0/0 |
| 8 | 29,384 | 28,709 | 7,734 | 7,059 | 675 | 2.30% | 784 | 0/0 |
| 16 | 18,510 | 17,835 | 7,678 | 7,003 | 675 | 3.65% | 784 | 0/0 |
| 32 | 18,478 | 17,803 | 7,646 | 6,971 | 675 | 3.65% | 784 | 0/0 |

All savings are in Conv; Linear cycles remain unchanged. P=1 uses the unchanged
scalar path, so banked traffic counters are not applicable. Conv reductions are
8.73% / 8.79% / 8.83% at P=8/16/32 respectively.

The analytical within-row opportunity was 650 clocks. The measured saving is
675: skipping 650 within-row checks plus 25 row-boundary checks explains it
exactly, without changing the row scanner/refill algorithm. This is a
source-derived attribution of the measured delta, not a sampled saved-model FSM
history. Initial preparation and final draining remain.

The controlled one-group, same-row producer initiation interval is 10 clocks
(previously 11). Actual saved-model initiation also includes refill and ownership
waits; at P=2/4 replay dominates and the shorter local interval is hidden.
Existing telemetry reports activation lane-wait events, **not elapsed exposed
preparation clocks**. Per-model exposed preparation wait cycles were not
separately sampled and are not inferred from that lane-event counter. Direct
controller observations above demonstrate five eliminated producer idle clocks
and five fewer consumer-empty clocks in the six-window fast schedule.

Each buffered run measures 784 Conv external value reads, zero read/write stalls
and zero activation conflicts, matching Phase 2. Local requests/captures remain
676×9=6084 by construction. All-stage external reads remain
27824 / 17008 / 11600 / 6192 / 6192 for
P=2/4/8/16/32, with zero read/write stalls in both stages. Parameter telemetry
matches the retained Phase 2 logs exactly at every buffered P. Downstream stage
logic is unchanged. No external traffic is traded for the saving.

## Full MNIST comparison

The focused P=8 saved-vector run passed exact outputs at **587545 execution
cycles**, identical to Phase 2 (zero cycles saved). Conv1 takes 28267 cycles;
Conv2 takes 452022. Their external value reads are 784 / 6272, both with zero
read/write stalls. Other stages take 3931 / 1974 / 100396 / 528 / 420 clocks;
the pooling stages report 1 / 9 read stalls, respectively, and all write stalls
are zero. The second convolution has 288 taps and multiple output-channel groups;
replay hides preparation. The simple-model throughput gain does not transfer
uniformly to this graph. All six full-MNIST configurations passed exact
saved-vector comparison.
Every total matches its supplied Phase 2 baseline (0.00% improvement).

| P | Phase 2 total | New total | Saved | Conv1 cycles | Conv2 cycles | Conv reads (1/2) | Conv write stalls (1/2) |
| --- | ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 4,701,000 | 4,701,000 | 0 | 225,797 | 3,612,677 | n/a | n/a |
| 2 | 2,346,866 | 2,346,866 | 0 | 112,953 | 1,807,092 | 784/6272 | 0/0 |
| 4 | 1,174,004 | 1,174,004 | 0 | 56,493 | 903,734 | 784/6272 | 0/0 |
| 8 | 587,545 | 587,545 | 0 | 28,267 | 452,022 | 784/6272 | 0/0 |
| 16 | 305,161 | 305,161 | 0 | 25,128 | 226,166 | 784/6272 | 23394/0 |
| 32 | 153,223 | 153,223 | 0 | 12,582 | 113,270 | 784/6272 | 11613/0 |

Both buffered Conv stages report zero read stalls at every P and retain
784 / 6272 external activation value reads. At P=32, Conv1 write stalls are
reported explicitly above; faster preparation does not remove downstream write
backpressure. P=1 banked traffic fields are not applicable. Conv cycle columns
are new measurements; separate full-MNIST Phase 2 Conv-stage logs were not
rerun, so the baseline comparison for this graph uses the supplied total counts.
The second convolution's T=288 preparation has a 289-clock latency and a
290→289 already-free initiation interval by the generic control schedule;
that interval was not independently sampled in the saved-model simulation.

## Generated RTL and physical evidence

Matching normalized RTL comparison: SIMPLE_MNIST P=4 retains 54 module
definitions and 26 memory arrays; only `BufferedConvControl` differs, retaining
175 register bits with profiling/verification enabled. Production MNIST P=8
retains 187 definitions and 71 memory arrays; only the two specialized
`BufferedConvControl` modules differ, retaining 74 / 90 register bits. No module,
register, snapshot storage or row memory is added. The change is next-state mux
logic, with cache request/address outputs still driven by registered state.

Non-profiling production and model RTL contain no stage/delivery/parameter
measurement markers, traffic ports or test probes. SIMPLE_MNIST P=8 profiling
on/off both pass at 28709 execution / 28817 transaction cycles. The four-way
verification/profiling gate test passed in the 52-case suite. Full MNIST P=8
profiling on/off also both pass at **587545 execution / 587653 transaction
cycles**. The repeated-model comparisons cover one unchanged trusted vector per
configuration; they are exact tensor checks, not accuracy measurements.

The isolated MNIST P=8 implementation completed and passes the unchanged
100 MHz setup/hold constraints. Both builds use Mini `xc7a200tfbv484-2`,
50→100 MHz PLL, production XDC and async-I/O Tcl, Vivado 2026.1 build 6511674,
two synthesis/implementation threads and existing physical optimization. Project
settings differ only in RTL/build paths; model/parameter, initialization and
clock-output hashes match. Production source hashes match the candidate's
elaboration receipt. Phase 2 reports/checkpoints remain intact.

| Routed metric | Phase 2 | Phase 3A | Change |
| --- | ---: | ---: | ---: |
| Slice LUTs | 18934 | 18936 | +2 |
| Slice FFs | 13746 | 13755 | +9 |
| BRAM tiles | 145 | 145 | 0 |
| DSPs | 152 | 152 | 0 |
| Setup WNS | +0.110 ns | +0.320 ns | +0.210 ns |
| Hold WHS | +0.058 ns | +0.048 ns | −0.010 ns |
| Pulse-width WPWS | +3.870 ns | +3.870 ns | 0 |
| Setup / hold failing endpoints | 0 / 0 | 0 / 0 | 0 |

The corresponding **synthesis-stage** comparison is 20816→20835 LUTs,
13558→13567 FFs, 145→145 BRAM tiles and 152→152 DSPs. These counts must not be
mixed with routed utilization. No functional state bits were added in emitted
RTL; mapped FF differences reflect synthesis/implementation choices.

Phase 2's worst setup path is `banked/stageIndex_reg[0]/C` →
`banked/fabric/results_2_1_reg[3]/R`, 9.362 ns data delay (1.408 ns logic,
7.954 ns routing). Phase 3A's is `banked/fabric/needed_0_0_reg/C` →
`banked/fabric/memoryA_bank_5/ram_reg/ADDRBWRADDR[8]`, 9.167 ns data delay
(1.219 ns logic, 7.948 ns routing). Both paths have eight logic levels. Neither
worst path traverses snapshot
ownership or MAC acceptance. The positive slack is a routed observation; one
implementation does not establish that this control change inherently improves
frequency. No higher-P physical support is implied.

Final route log reports zero failed, unrouted or partially routed nets. Timing
reports show zero setup/hold total negative slack, and `check_timing` reports
zero unclocked registers and zero unconstrained internal endpoints. The existing
no-input-delay (2) and no-output-delay (1) counts remain. DRC and methodology
summary categories/counts exactly match Phase 2, with no error/critical entries
in those summaries. CDC retains the same UART RX→rxMeta **CDC-1 Critical** and
reset synchronization CDC-9 information finding. No constraints or waivers were
changed; this is a matching timing comparison, not a new CDC/board signoff.

Candidate evidence: `build/conv-handover/vivado/board/reports/route_*.rpt`,
`post_route.dcp`, `post_synth.dcp` and `build-receipt.txt`. Full Vivado console
log: `build/conv-handover/vivado/board/logs/build-20261030T090504-84013.log`.
The short redirected host log ended at the intentional turn interruption; the
preserved Vivado process completed its reports, bitstream and Tcl PASS receipt.
Initial read-only receipt verification detected absent output-hash fields because
the interrupted host did not perform Python finalization. After independently
recomputing the project signature and checking current production source hashes,
the standard `scripts.fpga_identity --receipt` finalization and subsequent strict
receipt verification both passed. The pre-finalization receipt and first failed
check remain in the experiment log directory. No mismatching identity was
ignored or replaced. The generated bitstream was never programmed.

## Reproduction and limits

Logs and baseline source are retained in `/private/tmp/nn2hl-conv-handover/`.
The user's existing `notes/BENCHMARK.md` edits are preserved.

```bash
sbt -Dnn2hl.verify=true compile \
  'testOnly model.ParallelConvSpec -- -z "measure same-row"'
CCACHE_SLOPPINESS= sbt -Dsimulator=verilator -Dnn2hl.verify=true \
  'testOnly model.ParallelConvSpec'
CCACHE_SLOPPINESS= sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 \
  -Dtests=1 -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true \
  -Dnn2hl.dualPortActivation=false 'testOnly top.ModelTopTest'
# Repeat P=8/2/16/32/1; repeat P=8 with profiling disabled.
# Run mnist_int8 at P=8 before extending its matrix.
make compile-model MODEL=mnist PARALLELISM=8 \
  FPGA_RTL_DIR=build/conv-handover/rtl FPGA_BUILD_ROOT=build/conv-handover/vivado
make -f vivado/Makefile build MODEL=mnist PARALLELISM=8 \
  FPGA_RTL_DIR=build/conv-handover/rtl FPGA_BUILD_ROOT=build/conv-handover/vivado
```

The intentional interruption also canceled the host-side full-MNIST P=32 native
compilation. Partial files and its log are preserved as `interrupted-mnist-p32/`
and `interrupted-mnist-p32.log`; that incomplete run is not counted as a pass.
The clean exact-reference retry passed at 153223 cycles and is recorded as
`mnist-p32-retry.log`. Across both models, all twelve profiled matrix runs and
two profiling-disabled P=8 controls passed (14 completed saved-model cases).

The initial baseline test compilation failed on a missing test-only `log2Ceil`
qualification; the corrected retry and optimized schedule test passed. The
sandbox's first sbt launch could not access its boot lock; runs use approved
cache access. No numerical failure was concealed or assertion weakened.

## Remaining bottlenecks and recommendation

Ten-clock preparation still exceeds nine accepted replay clocks in the small
single-group case. Its remaining consumer gap is required by the current read
pipeline and completed-snapshot publication contract. When release coincides
with final capture, `waitFree` still costs one registered check; the controlled
aligned schedule records starts `9,19,30,40,50,60`, with final capture and
release both at 28 and one ownership-wait clock. This is the smallest safe
alternative to forwarding combinational acceptance.

Slower channel-group replay, row refill/scan work, startup/tail commits and
Linear execution remain workload-dependent bottlenecks. The two-entry protocol
cannot eliminate ownership stalls under uneven lane acceptance. No extra buffer,
read bandwidth, spatial/reduction parallelism or refill redesign is included.
The matching routed comparison passes at 100 MHz with negligible resource growth. This supports adopting the focused
handover change: it improves preparation-limited SIMPLE_MNIST configurations,
while leaving replay/commit-limited full-MNIST totals unchanged at all six P values.
No further architectural optimization is included.
