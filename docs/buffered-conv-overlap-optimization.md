# Buffered Conv snapshot/replay overlap

Baseline: `1dc9a6b2508b2901ba8cb5c079d057ad411dd9a6` (Phase 1).
Scope: two snapshot entries and independent preparation/replay ownership.

## Dependencies established before implementation

`ConvWindowStorage` currently retains one unreset register vector of T signed
input-width values. Its synchronous row-cache port accepts one enabled read per
clock; the bank/slot select is registered alongside the RAM read. Phase 1 carries
index, in-bounds and valid metadata for one clock, then captures either data or
padding zero. The final capture edge makes replay available in the next cycle.

`BufferedConvControl` currently uses one FSM for refill, snapshot and replay.
`ox/oy` address the current window; `position` is its linear replay ordinal.
Each complete snapshot replays T taps for ceil(C_out/P) output-channel groups.
`BufferedConvStage` tracks each lane's acceptance; only all active recipients'
acceptance advances the tap/group. Thus snapshot data must remain stable even
when only some lanes have accepted a stalled broadcast. Parameter reads follow
lane acceptance, while result queues and the physical commit barrier operate
independently downstream. No arithmetic/stage-wiring change is needed.

Row tags/populated bits identify kernel-height slots. The existing row scanner
loads only absent rows, reserves refill metadata in a four-entry FIFO, and marks
a row populated only on its last accepted response. External requests and
responses may stall; local snapshot reads cannot. Cache refill and snapshot
reads must remain mutually exclusive. Replay uses only the completed register
snapshot, so it does not use the cache read port or depend on resident row tags.

The present FSM's replay state and single snapshot prevent overlap. Separating
producer spatial coordinates from the consumer ordinal and adding a second
snapshot allows the next preparation to run independently. Refill for a later
window is safe only after all reads of the prior window have been captured;
replay of its register snapshot does not prevent row eviction. The producer
will retain the exact row scan/refill/eviction algorithm, with no concurrent
refill and snapshot read and no second row cache.

## Ownership and schedule

Two ready bits and one-bit producer/consumer entry selectors describe ownership.
The producer may write only its free entry. It sets ready only on the final
indexed response capture, then advances its row-major coordinates and toggles
entry. The consumer reads only a ready entry, holds it across every channel
group/stall, and clears ready/toggles only on final tap/group acceptance.
Preparation stops when both entries are occupied. Completion includes producer
completion, both entries consumed and all refill/local responses drained;
existing stage result queues and physical write completion remain authoritative.

The Phase 1 one-cycle metadata pipeline retains the destination entry as well
as tap index and padding flag. Reset invalidates both entries and pending valid,
resets selectors/traversals and gates requests/writes/replay. Partial unreset
data can never authorize replay. No speculative window beyond the final spatial
position is prepared.

Same-row conceptual schedule, with one group and a MAC accepting every clock
(numbers describe this ideal schedule, not measured model execution):

| Clock | Producer | Consumer |
| --- | --- | --- |
| 1–9 | Issue window 0 taps into A | Idle |
| 10 | Capture final A tap, publish A | Idle |
| 11 | Registered free-entry check for B | Replay A tap 0 |
| 12–19 | Issue B taps 0–7, capture prior taps | Replay A taps 1–8 |
| 20 | Issue B tap 8, capture tap 7 | Wait for B |
| 21 | Capture final B tap, publish B | Wait for B |
| 22 | Registered free-entry check for A | Replay B tap 0 |

With 18/36 accepted replay clocks per window (P=4/2), B is ready before A is
consumed, so handover needs no extra consumer bubble. With nine replay clocks
(P>=8), the ten-clock preparation plus registered free-entry check limits this
simple producer to eleven clocks per same-row window. This intentional local
ownership bubble avoids a MAC-ready-to-cache-address path. Row transitions add
the original row checks/refill latency. No row is read until its final refill
response and no new refill starts while an earlier local read remains pending.

The ready flags do not describe downstream result completion: an entry can be
reused once all its operands are accepted, since scalar cores retain accepted
operands. Result queues, final markers and the external physical write barrier
remain unchanged. This also allows the final prepared entry to be consumed
exactly once while the producer has already entered its done state.

## Implementation and focused verification

Hardware changes are confined to `control/BufferedConvControl.scala` and
`memory/ConvWindowStorage.scala`. `generator/BufferedConvStage.scala` is
unchanged: lane/channel assignment, acceptance masks, parameter banks, fused
operators, output addressing, queues and commit rules retain their original logic.
The eight-state producer replaces the replay state with a free-entry wait;
consumer tap/group advancement remains acceptance-driven. There is no generic
queue, spatial parallelism, new external RAM or row-cache copy.

`src/test/scala/generator/ParallelConvSpec.scala` retains all existing coverage
and adds two controller overlap tests plus an independent lane-pause stage test.
Test-only observation ports report captures, pending local responses, entry-ready
bits and refill activity; production modules have no new diagnostic ports or
counters. The stage harness holds lane zero before its first offered operand,
while the other three lanes must accept tap zero exactly once. After release,
all addressed results are checked against the independent convolution oracle;
both runs use different signed inputs. Existing tests continue to check held
writes, channel groups, padding, wrapping, fused tails and final draining.

The complete 50-case buffered Conv suite passed (9m46s). After adding the lane
case and strengthening the gating check, the two selected cases also passed.
The Phase 1 isolated pipeline/reset case and production compilation passed.
No assertion, expected value or timeout was weakened. New functional ownership
assertions are guarded by `Verification.enabled`. The gating test checks their
presence independently of `Profiling.enabled` in all four combinations.

Measured controller stress schedules (same result on two complete restarts):

| Geometry | Total test clocks | Captures concurrent with valid replay | Both entries ready | Refill concurrent with valid replay | Replay waiting after consumption began |
| --- | ---: | ---: | ---: | ---: | ---: |
| C_in=2, C_out=5, 4×5, K=3, S=1, pad=1, P=4 | 1,246 | 306 | 573 | 92 | 53 |
| C_in=1, C_out=2, 4×5, K=2, S=2, pad=0, P=4 | 292 | 8 | 60 | 4 | 100 |

These deliberately stalled schedules prove overlap, prepared-entry holding and
consumer waiting; their clocks are not saved-model benchmark clocks. Operand,
tap, group and position are checked on every valid clock, including stalls.
All input addresses must be fetched once, with no duplicate physical reads.
Each geometry is also canceled during initial preparation, with a pending
next-window response during replay, and with both entries ready. Reset must
clear both ready bits and every restarted transaction is checked afresh.

Two development failures are retained outside source: the first stress schedule
hid its entire short refill delay and therefore failed the required waiting
coverage assertion (extended the injected delay); the first lane-test probe
violated Chisel module visibility at elaboration (removed that probe and used
stage I/O, with overlap observed by the controller tests). Neither was a
numerical hardware failure or a reason to weaken coverage.

## Reproduction and evidence

Run from the repository root with the existing dependencies:

```bash
sbt -Dsimulator=verilator -Dnn2hl.verify=true compile \
  'testOnly model.ParallelConvSpec'
CCACHE_SLOPPINESS= sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 \
  -Dtests=1 -Dparallelism=4 -Dnn2hl.verify=true -Dnn2hl.profile=true \
  -Dnn2hl.dualPortActivation=false 'testOnly top.ModelTopTest'
# Repeat P=2/8/16/32/1; repeat P=4/8 with profiling disabled.
make compile-model MODEL=mnist PARALLELISM=8 \
  FPGA_RTL_DIR=build/conv-overlap/rtl FPGA_BUILD_ROOT=build/conv-overlap/vivado
make -f vivado/Makefile build MODEL=mnist PARALLELISM=8 \
  FPGA_RTL_DIR=build/conv-overlap/rtl FPGA_BUILD_ROOT=build/conv-overlap/vivado
```

`CCACHE_SLOPPINESS=` uses strict native compiler-cache checks, avoiding the known
cross-directory precompiled-header reuse issue without changing hardware.
Raw logs, model-test RTL copies, comparison scripts and preserved baseline
reports are under `/private/tmp/nn2hl-conv-overlap/`. Original routed MNIST
artifacts and the user's `.gitignore`/`notes/BENCHMARK.md` changes are preserved.
No models were retrained and no numerical references were generated or modified.
No device programming is part of this work.

## Saved simple MNIST benchmark results

Existing integer vector 000, unchanged model/parameters, strict provenance,
Verilator, INT8 stored activations, default precision (requantize 32 / Softmax
24), chaining/views enabled, scalar activation banks and verification enabled.
Phase 1 values are the supplied baseline and retained passing Phase 1 logs.
The fresh P=4 baseline rerun reproduced 19,298 Conv / 51,766 total exactly.
Every after-change run passed exact final values, tensor length, masks and last.

| P | Phase 1 Conv | Overlap Conv | Phase 1 total | Overlap total | Cycles saved (each) | Conv reduction | Total reduction |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 48,677 | 48,677 | 156,862 | 156,862 | 0 | 0.00% | 0.00% |
| 2 | 31,660 | 24,410 | 85,764 | 78,514 | 7,250 | 22.90% | 8.45% |
| 4 | 19,298 | 12,373 | 51,766 | 44,841 | 6,925 | 35.88% | 13.38% |
| 8 | 13,134 | 7,734 | 34,784 | 29,384 | 5,400 | 41.11% | 15.52% |
| 16 | 13,078 | 7,678 | 23,910 | 18,510 | 5,400 | 41.29% | 22.58% |
| 32 | 13,046 | 7,646 | 23,878 | 18,478 | 5,400 | 41.39% | 22.61% |

All saved cycles are in Conv. Buffered Linear remains 54,102 / 32,466 / 21,648 /
10,830 / 10,830 clocks respectively, and total remains Conv + Linear + two
transition clocks. P=1 retains its scalar execution path and counts. Input load
and output drain are outside these execution counters.

| P | Conv external value reads before → after | All-stage value reads before → after | Read stalls before → after | Write stalls before → after | Row-refill packets before → after |
| --- | ---: | ---: | ---: | ---: | ---: |
| 2 | 784 → 784 | 27,824 → 27,824 | 0 → 0 | 0 → 0 | 392 → 392 |
| 4 | 784 → 784 | 17,008 → 17,008 | 0 → 0 | 0 → 0 | 196 → 196 |
| 8 | 784 → 784 | 11,600 → 11,600 | 0 → 0 | 0 → 0 | 112 → 112 |
| 16 | 784 → 784 | 6,192 → 6,192 | 0 → 0 | 0 → 0 | 56 → 56 |
| 32 | 784 → 784 | 6,192 → 6,192 | 0 → 0 | 0 → 0 | 28 → 28 |

Value reads and stalls are measured stage counters; both stages report zero
read/write stalls and activation conflicts. Refill packets are source-derived
from 28 × ceil(28/P), not separately instrumented. Each of 784 input pixels is
loaded once; local cache reads/snapshot writes remain 6,084 each, as derived
from 676 windows × nine taps. Conv parameter traffic remains **48,672 weight
reads, 5,408 bias reads, zero broadcasts and zero parameter waits** at every
buffered P. No memory/parameter traffic is traded for the speedup. P=1's banked
profiler read fields are not applicable and must not be interpreted as zero
physical scalar memory traffic.

Profiling on/off controls passed identical exact outputs and identical execution
and transaction counts: P=4 **44,841 / 45,048**, P=8 **29,384 / 29,492**
(execution / transaction). Non-profiling RTL has no stage, delivery or parameter
measurement print markers or buffered traffic ports. The test-only observation
ports are also absent. No new production profiling counters were introduced.
The independent four-combination verification/profiling elaboration test passed.

Across this work, nine clean saved-model cases passed: one fresh baseline, six
after-change configurations and two profiling controls. No full Scala CI sweep
was run. Saved identities match Phase 1:

```text
model.json c35abb8748b77b4d421d7481059a398e3e5aa2d1ed916b12461fb8b1eb76a640
manifest   89ebd431b80f6c5bef439dd35111a52eeb856e8bbfe57a08582eecc4223f8314
input_000  da29c00054885137a2243f26bc802256c503bff125721d114994644a0d8dfecf
output_000 0da60d57edb333e250721a30252e33db695c576fa7487a9ca0ac78b848612786
```

## Throughput interpretation

The measured reduction is **7,250 / 6,925 / 5,400 / 5,400 / 5,400 clocks** for
P=2/4/8/16/32. It is not a uniform or automatically complete hiding of all 6,760
preparation clocks. The first window still needs initial preparation, and row
checks/refills, entry ownership, final replay and downstream completion remain.

A source-derived reconciliation is consistent with every measured delta:

- At P=2, 36 accepted replay clocks provide enough slack for each subsequent
  ten-clock snapshot. Hiding 675 × 10 = 6,750 snapshot clocks plus 500 clocks
  of row-transition work explains the measured 7,250-clock gain.
- At P=4, 18 accepted replay clocks similarly hide 6,750 snapshot clocks. After
  the eleven-clock producer interval, seven clocks of slack per row transition
  can hide another 25 × 7 = 175 clocks, matching 6,925 saved clocks.
- At P>=8, nine accepted replay clocks are shorter than the eleven-clock
  producer interval. The same-row cadence changes from 10+9=19 to 11 clocks:
  675 × (19−11) = 5,400 clocks, exactly the measured gain. Row-refill work stays
  exposed on the producer critical schedule. P=16/32 retain fewer refill packets
  and different final write tails, hence their existing small stage differences.

These counts explain the measurements from the implemented schedule; per-window
saved-model state histories were not sampled, so the reconciliation is not a
separately measured queue-stall attribution. The controller stress traces above
are direct evidence of concurrent capture/replay, full-entry holding, row-refill
overlap and replay waiting. At high P the remaining bottleneck is preparation
throughput plus ownership bubbles; extra lanes still cannot split one spatial
window. At low P, replay and the unchanged Linear stage dominate.

Next experiments, not implemented here, are to measure the registered free-entry
bubble's timing/throughput tradeoff and local-read bandwidth limits with matching
routed evidence. Row-refill optimization or spatial/reduction parallelism would
be separate architectural work. No further architecture change is part of this
phase.

## Generated RTL and hardware overhead

Matching profiled P=4 `ModelTop.sv` files contain 54 module definitions before
and after. After comment/whitespace normalization, only `BufferedConvControl`
and `ConvWindowStorage` differ; no module is added, removed or duplicated.
Excluding simulation randomization registers, control registers increase from
170 to 175 bits and storage registers from 132 to 204 bits. The **72 additional
data bits** are exactly one nine-tap INT8 snapshot; the **five control bits** are
two ready flags, producer/consumer selectors and the response entry tag.
The eight-state FSM and existing spatial/tap counters are reused.

In general, additional snapshot storage is T × inputWidth bits and ownership
adds five bits per buffered Conv stage. The emitted memory-array count remains
26 for the P=4 benchmark. Row-cache RAM count, dimensions, ports, enabled
synchronous read selection and masked refill write logic are unchanged. The
new snapshots remain independent register vectors with per-entry write enable.
Two existing-style T-to-1 replay selections feed a two-input entry selector;
there is no arithmetic, runtime division/modulo, cache copy or new RAM port.
The producer address path depends on registered ownership/coordinates, not
combinational MAC acceptance. Mapped resources and routing still require Vivado.

The physically compared MNIST graph has nine taps in Conv1 and 288 in Conv2,
so its source-level additional snapshot storage is 72 + 2,304 = **2,376 bits**,
plus ten ownership bits. This differs from the 72-bit benchmark storage addition;
resource figures from that graph must not be attributed to simple MNIST.

Production MNIST P=8 RTL independently confirms the same scope: 187 definitions
before/after, with only the two specialized `BufferedConvControl` and two
`ConvWindowStorage` definitions changed. No production stage/core/parameter,
activation-fabric, board/clock/reset or UART module changes. No stage profiling
prints, test probes or newly guarded ownership assertions appear in this
non-verification, non-profiling production elaboration.

## Routed FPGA comparison

The existing **+0.182 ns** result belongs to **mnist_int8 P=8**, not the saved
simple MNIST cycle benchmark. Its stored RTL source hashes match the requested
Phase 1 commit and its original build receipt verifies. The comparison uses
MNIST's same model/parameter and initialization hashes, precision, scalar banks,
quantized input contract, 115200 baud, Mini `xc7a200tfbv484-2`, 50→100 MHz PLL,
Vivado **2026.1**, two synthesis/implementation threads and existing physical
optimization settings. Production XDC, clock-wizard constraints and
`vivado/clocking/async_io.tcl` are unchanged. The new build is isolated under
`build/conv-overlap/{rtl,vivado}`; the original reports/checkpoints are preserved.

| Routed metric | Phase 1 | Overlap | Change |
| --- | ---: | ---: | ---: |
| Slice LUTs | 17,798 | 18,934 | +1,136 (+6.38%) |
| Slice FFs | 11,340 | 13,746 | +2,406 (+21.22%) |
| LUTs as distributed RAM | 1,998 | 1,998 | 0 |
| BRAM tiles | 145 | 145 | 0 |
| DSPs | 152 | 152 | 0 |
| Setup WNS | +0.182 ns | +0.110 ns | −0.072 ns |
| Hold WHS | +0.058 ns | +0.058 ns | 0 |
| Pulse-width slack WPWS | +3.870 ns | +3.870 ns | 0 |
| Setup/hold failing endpoints | 0 / 0 | 0 / 0 | 0 |

Mapped FF growth is close to, but not identical to, the source-level 2,386-bit
addition: synthesis/physical mapping and control optimization account for the
remaining difference. The additional LUTs implement snapshot selection/write
decode and changed control/mapping. There is no added BRAM, distributed RAM,
DSP or replicated MAC/parameter capacity. These are MNIST resource results;
simple MNIST's additional snapshot is only nine bytes.

Baseline worst setup path: activation fabric `requests_2_address_0_reg[0]/C`
→ `memoryB_bank_7/ram_reg/ADDRBWRADDR[14]`, seven logic levels, 9.232 ns data
delay (1.465 ns logic / 7.767 ns routing).
New worst setup path: `banked/stageIndex_reg[0]/C`
→ `banked/fabric/results_2_1_reg[3]/R`, eight logic levels, 9.362 ns data delay
(1.408 ns logic / 7.954 ns routing). Neither reported worst path passes through
the snapshot mux. These are different mapped paths in unchanged fabric/control
RTL; a single implementation does not isolate the cause of placement differences.

Routed setup/hold passes at the existing 100 MHz constraints, with a **smaller,
still narrow +0.110 ns setup margin**. No improved FPGA frequency is claimed.
`check_timing` reports no unclocked registers or unconstrained internal endpoints.
The existing no-input-delay (2) and no-output-delay (1) counts remain. DRC and
methodology warning categories/counts match baseline, with no error/critical
entries in those summaries. CDC also matches baseline: one **CDC-1 Critical**
at UART RX → `rxMeta_reg/D`, and one CDC-9 informational reset synchronization
finding. Neither constraints nor waivers were changed to conceal these findings.
This comparison is not a full CDC/board signoff and no board inference/programming
was performed.

Routed evidence: `build/conv-overlap/vivado/board/reports/route_{timing,utilization,check_timing,drc,methodology,cdc}.rpt`
and `post_route.dcp`. Original counterparts are under
`vivado/build/mnist_int8/p8/xc7a200tfbv484-2/ShengtengMiniTop/board/`.
The complete console log is retained at `/private/tmp/nn2hl-conv-overlap/vivado.log`.

The isolated Vivado build completed successfully, wrote its timing/implementation
PASS receipt and passed the standard read-only receipt verification against the
actual artifacts. The bitstream was generated but never programmed. The final
source diff is limited to the two hardware files, focused test additions and
this report; the pre-existing user edits are untouched.
