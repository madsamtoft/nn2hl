# Parallel scalar Conv execution

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Power-of-two P assigns flattened output window `o` to lane `o % P`.
`BankedStageScheduler` instantiates P independent scalar `StageScheduler` chains,
each containing an unchanged `operators.Conv(taps)` and its compatible tails.
Every lane reduces input channels, kernel rows and kernel columns in the original
order. Accumulation, INT32 wrapping, bias addition, ReLU/requantization order,
rounding, saturation, pipeline registers and response-hold behavior are unchanged.
P=1 retains `StoredConv`, `WindowControl`, the original executor and cycle boundary.

## Work and activation delivery

`ConvLaneTraversal` advances windows `lane, lane+P, ...`, using constant coordinate
increments with row/plane carries. Each window consumes all input channels before
advancing. Output groups may cross spatial rows and output channels; assignments
may be partial or empty. No runtime division/remainder, output identity or tensor
traversal was added to scalar Conv arithmetic.

The existing dispatcher reserves ordered activation responses and traversal
metadata into independent operand FIFOs. The existing 2P activation banks resolve
conflicting addresses and broadcast equal physical reads. Disabled padded taps
return zero through the same reserved path without issuing activation reads;
their weights still participate in the unchanged scalar reduction. Physical
input channel spacing comes from `StagePlan.inputStorage`.

Each lane's logical result counter advances by P only on final-chain output
acceptance. The existing addressed result queues map it through `outputStorage`,
including spaced Conv destinations and shape/element-wise tails. Global final
write is determined from the total result count, independently of lane-local
`last`. Stage drain still waits for dispatcher, chains and results; ownership
changes only after the existing fabric's final physical write commit and read
drain. Softmax retains its explicit scalar fallback. Conv attributes outside the
original scalar support (group/dilation, asymmetric pads/strides, nonsquare
kernels) retain their existing validation errors.

## Shared parameters and acceptance

`ConvParameterDelivery` banks whole output-channel kernels, using
`B = min(P, nextPowerOfTwo(outputChannels))`:

```
bank       = outputChannel % B
weight row = (outputChannel / B) * taps + tap
bias row   = outputChannel / B
```

Each weight/bias occurs exactly once. Nonempty banks own one original synchronous
`ParameterMemory` per weight/bias partition; empty banks emit no ROM. The common
content-addressed hex writer emits Conv partitions under `generated/parameters/conv/`.
Existing model files are never rewritten. The existing Vivado project helper
registers exactly the referenced partition files.

Each bank selects a ready scalar request with round-robin priority, then broadcasts
to all ready lanes requesting that same local weight row. Distinct addresses in
one bank wait; other banks proceed independently. Requests include only lanes
whose activation is already buffered and whose scalar core is ready. A grant
simultaneously accepts that activation and issues its ROM read. Registered bank
selection aligns weight and first-tap bias exactly one cycle later. Conv's
existing hold registers preserve that response when a subsequent output stall
freezes the operand. This bounded parameter selection adds no response queue,
prefetch pipeline, activation fabric, internal MAC lane or complete-ROM copies.

Parameter channel/plane/address cursors advance only on that lane's acceptance,
independently of traversal reservations and result writes. Reset cancels cursors,
arbitration and cores together; ROM contents persist. In-order operand FIFOs and
the unchanged Conv boundary assertions check reduction metadata alignment.

Broadcast address comparisons are computed from registered lane addresses before
arbitration and shared across banks. The selected one-hot request gates these
precomputed matches. This keeps the wide selected-ROM-address mux off the scalar
acceptance path; ROM addressing itself retains the same round-robin winner.

Channel banking is chosen for spatial kernel reuse and independent channel access.
The Conv-heavy benchmark measures zero parameter lane-wait cycles at P=2/4,
with weight broadcast serving 10,584/15,876 of 21,384 tap deliveries. Independent
stall stress deliberately breaks alignment and exercises arbitration progress;
such divergent taps in one channel can serialize. No near-P scaling claim is
made for arbitrary conflict-heavy traffic.

## Verification and reproduction

Evidence, input identities, logs, generated production RTL, route reports and
checkpoints are retained under `build/parallel-conv/`. `input-identities.json`
identifies existing MNIST/simple-MNIST artifacts and saved references before
testing. Neither model is trained, re-extracted or given regenerated vectors.
Saved model references use integer comparison and fractional precision 32/24.

Run the focused suite with:

```
sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.ParallelConvSpec"
```

It covers P=1/2/4, multiple channels, odd/non-divisible tensors, stride/padding,
entirely padded windows, channel-crossing/empty assignments, signed extremes and
INT32 wrap, repeated/shared kernels with distinct biases, independent scalar
stalls, delayed spaced activation responses, held addressed writes, reset during
pending work, repeated models and chained/separately stored tails. Structural
checks cover P=2/4/8: P scalar Conv cores, exactly 2P activation banks, unique
parameter capacity, no `StoredConv` copies, and no new runtime divide/remainder.
Existing fabric tests cover conflicts, ordered broadcast responses, delayed
physical commits and ownership fences. Dispatcher tests cover independent stalled
broadcast recipients. Use the affected regression selection in `regression.log`.

`StageMeasurements` emits verification-only stage, lane, parameter and delivery
counters. Stage cycles span stage start to physical stage finish. Acceptance
utilization is scalar accepted taps divided by P times stage cycles (padding taps
included); Conv can accept one tap per clock. Enabled logical activation reads
minus physical reads gives avoided broadcast reads. Parameter waits count ready
lanes denied by a parameter conflict. Activation waits count ready, active lanes
without a buffered activation; result waits count final-chain output stalls.
These lane-clock sums can exceed stage clocks and overlap other stall categories.
P=1 physical fabric/parameter diagnostics are unavailable; zeros in those fields
are not measurements of absent traffic. Parameter fields instrument Conv only;
zeros on other stage types do not count their parameter traffic. Production
hardware contains none of these verification counters.

The fixed standalone fixture uses 3 input channels, 8 output channels, a 9×11
input, a 3×3 kernel, stride 1, padding 1 and Conv → ReLU → Requantize. It executes
two identical model transactions per P, comparing every integer result.

| P | Conv stage cycles | Model cycles | Stage speedup | Model speedup |
| ---: | ---: | ---: | ---: | ---: |
| 1 | 21,389 | 22,481 | 1.00 | 1.00 |
| 2 | 10,718 | 11,271 | 2.00 | 1.99 |
| 4 | 5,361 | 5,642 | 3.99 | 3.98 |

Model cycles include loading/execution/gather, excluding the initial idle clock.
All P values perform 21,384 scalar taps and 792 complete windows. The routable
ONNX benchmark uses the same geometry with separately identified parameters:

```
python3 -m verification.benchmarks.parallel_conv
python3 verification/generate_reference.py --model parallel_conv_int8 --tests 2 --seed 42
```

Consume its saved node/model vectors at P=1/2/4. Emit production
`top.FPGATop parallel_conv_int8 <P> 100000000 115200` with verification disabled.
Routing uses Vivado 2026.1 build 6511674, `xc7a200tfbv484-1`, six threads, normal
synthesis, opt/place/phys-opt/route and the unchanged 10 ns board XDC. The saved
route Tcl writes reports/checkpoints without generating a bitstream or programming
hardware. Full MNIST routing follows standalone benchmark verification/routing.
The supplied board constraints leave RESET/UART I/O delays unspecified; reported
closure concerns constrained internal paths, not external I/O or board execution.

## Standalone measurements

The separately identified ONNX benchmark passes both saved vectors at every node
and complete model for P=1/2/4. Its integer vectors also match the unfused original
ONNX outputs exactly. First/repeated complete-model transactions take
22,482/22,481, 11,272/11,273 and 5,643/5,644 clocks; these include the initial idle
clock and the existing immediate-restart boundary, unlike the settled fixture
table above. Conv stage cycles are unchanged between these two fixtures.

| P | Activation reads | Enabled activation operands | Padding taps | Weight reads | Bias reads | Weight broadcasts | Parameter lane waits |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | unavailable | unavailable | unavailable | unavailable | unavailable | unavailable | unavailable |
| 2 | 18,600 | 18,600 | 2,784 | 10,800 | 400 | 10,584 | 0 |
| 4 | 18,600 | 18,600 | 2,784 | 5,508 | 204 | 15,876 | 0 |

This workload broadcasts parameters but has distinct simultaneous activation
addresses. P=2/4 observe 12/42 accepted activation transactions containing bank
conflicts, with zero fabric read/write backpressure and zero result stalls.
Activation supply waits total 42/40 lane-clocks, including startup/drain.
Accepted-tap utilization is 99.76%/99.72%. Odd 99-position channel planes require
some simultaneous accesses to different channel banks, explaining the extra
weight reads beyond ideal groups of P. Final drain and dispatch account for the
small remaining stage overhead.

All standalone routes meet the unchanged internal 10 ns clock:

| P | LUTs | FFs | BRAM tiles | DSPs | WNS / TNS (ns) | WHS / THS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 591 | 455 | 2 | 2 | +1.563 / 0 | +0.062 / 0 |
| 2 | 1,257 | 1,119 | 4 | 4 | +1.315 / 0 | +0.085 / 0 |
| 4 | 3,462 | 2,033 | 8 | 8 | +0.253 / 0 | +0.035 / 0 |

Setup, hold and pulse-width failing endpoint counts are zero. Pulse-width slack
is +4.500/+3.750/+3.750 ns. Every routable net is routed, with zero routing errors,
unclocked registers, unconstrained internal endpoints or combinational/latch loops.
The saved methodology/DRC reports retain existing missing RESET/UART delays,
board configuration-voltage warnings and RAM/DSP pipeline advisories. Buffer
ownership prevents activation read/write address collisions; adding RAM response
registers would change the preserved scalar timing contract.

Worst paths map to existing source boundaries:

- P=1: weight BRAM output to the scalar MAC's DSP operand, 4.764 ns data delay,
  one LUT level. The DSP endpoint also has a 3.740 ns setup requirement.
- P=2: shared weight BRAM through bank/hold selection to a scalar MAC DSP operand,
  4.875 ns data delay, one LUT level.
- P=4: fabric `writeHead` through queued write address selection to activation
  BRAM, 9.059 ns data delay, seven LUT levels and 7.273 ns routing. This is
  `BankedActivationMemory`'s existing head/lane/address selection dependency.

The benchmark retains 216 INT8 weights, 8 INT32 biases (1,984 logical parameter
bits), and 792 activation entries per buffer at every P. ROM instances increase
2/4/8, with no complete parameter copies. Small block-RAM partitions round up:
P=4 uses eight parameter RAMB18s plus eight activation RAMB18s. Independent scalar
pipelines and the existing fabric/queues increase LUT/FF use; P=4 has 1,928 fabric
LUTs and 1,249 stage LUTs. Logical capacity invariance does not imply invariant
physical resources.

## MNIST functional and cycle results

All 16 expanded saved MNIST node cases and the complete model pass exact integer
comparison at P=1/2/4, using the unchanged seed-42 vector and precision 32/24.
All 66 shared artifact/reference identities match the preceding Linear milestone;
all 68 existing files in this milestone's initial identity manifest remain
unchanged. P=1 MNIST and simple-MNIST production SystemVerilog match the saved
scalar baselines after removing source comments/locations (`p1-rtl-comparison.json`).

| Boundary | P=1 | P=2 | P=4 |
| --- | ---: | ---: | ---: |
| Conv1 stage, 1×3×3 reductions, 32×28×28 windows | 225,797 | 112,910 | 56,462 |
| Conv2 stage, 32×3×3 reductions, 64×14×14 windows | 3,612,677 | 1,806,350 | 903,182 |
| Main Linear stage | 803,075 | 401,548 | 200,780 |
| Final Linear stage | 2,583 | 1,302 | 786 |
| Complete model, existing test boundary | **4,701,797** | **2,346,486** | **1,173,628** |
| Complete-model speedup over P=1 | 1.00 | 2.00 | 4.01 |
| Matched preceding milestone's model cycles | 4,701,797 | 4,265,718 | 4,052,476 |
| Speedup over matched same-P baseline | 1.00 | 1.82 | 3.45 |

Both Conv stages distribute windows evenly. Conv1 produces 12,544 outputs per
lane at P=2 and 6,272 at P=4; Conv2 produces 6,272 and 3,136. At P>1 each stage
takes exactly assigned taps plus 14 clocks for dispatch, fill and committed drain.
Conv1 tap acceptance utilization is 99.988%/99.975%; Conv2 is
99.999%/99.998%. Stage speedups are essentially 2×/4×. The slight complete-model
speedup beyond P reflects the retained P=1 scheduler versus the existing banked
pooling/read overlap, not changed arithmetic.

| Conv traffic | P=2 Conv1 / Conv2 | P=4 Conv1 / Conv2 |
| --- | ---: | ---: |
| Physical activation reads | 215,168 / 3,276,800 | 215,168 / 3,276,800 |
| Disabled padding operands | 10,624 / 335,872 | 10,624 / 335,872 |
| Physical weight reads | 112,896 / 1,806,336 | 56,448 / 903,168 |
| Weight broadcast deliveries avoided | 112,896 / 1,806,336 | 169,344 / 2,709,504 |
| Physical bias reads | 12,544 / 6,272 | 6,272 / 3,136 |
| Parameter lane waits | 0 / 0 | 0 / 0 |
| Activation supply lane waits | 18 / 18 | 36 / 36 |

Both Conv stages have zero measured activation conflicts, fabric read/write
backpressure and final-chain result stalls. Activation addresses are distinct
within each window group, so the physical activation count does not decrease
with P; the banks deliver those reads concurrently. Parameter reads broadcast
perfectly within a channel. These measured patterns support channel banking
without kernel duplication or a more general parameter architecture.

Other stages retain their earlier constraints. Pool1/Pool2 take 15,691/7,853
clocks at P=2 and 7,851/3,933 at P=4. P=4 Pool2 observes one read-backpressure
clock and 3,136 conflicting transactions. Final Linear's ten neurons split
3/3/2/2, and Softmax remains serial at 420 banked clocks. These and tensor
load/gather/commit overhead explain remaining non-scaling. Model cycles exclude
UART transport and board execution.

Simple MNIST also passes its six saved nodes and complete model at every P using
its unchanged unseeded vector:

| Boundary | P=1 | P=2 | P=4 |
| --- | ---: | ---: | ---: |
| Conv stage | 48,677 | 24,350 | 12,495 |
| Linear stage | 108,183 | 54,102 | 32,466 |
| Complete model | 157,659 | 78,859 | 45,170 |

Its P=4 Conv improves 3.90×, with 936 conflicting activation transactions, 312
read-backpressure clocks, 1,288 activation supply lane-waits, no parameter waits
and no result/write stalls. The valid 3×3 convolution maps 26-wide output rows
onto 28-wide input rows: output groups crossing those row boundaries collide in
the four low-bit activation banks. Parameter broadcast still avoids 36,504 of
48,672 weight reads. The ten-neuron Linear tail's 3/3/2/2 split further limits
whole-model speedup to 3.49×. These are measured bandwidth/load-balance limits,
not changes to reduction arithmetic or quantization.

## Structural and protocol acceptance

The final affected set contains 182 distinct standalone cases across 24 suites:
the original 180-case regression plus the final 28-case Conv suite replacing its
26-case version. The final Conv/dispatcher/parameter-address run passes 48 cases;
repeated cases are not added to the distinct count. All six Python CI tests and
compiled Scala suite discovery pass. The three models at P=1/2/4 contribute 84
saved-reference node/model cases, with two benchmark vectors and one saved vector
for each existing model. Final source changes receive repeated affected node/model
verification; initial and final logs are retained separately.

Production FIRRTL is traversed from `FPGATop`, counting instances rather than
definitions and decoding each ROM's referenced file. Every Conv/Linear bank is
checked against its original parameter slice (`structure.json`). Logical learned
parameter and activation capacity stays constant:

| Model | INT8 weights | INT32 biases | Parameter bits | ROM instances P=1/2/4 | Conv cores P=1/2/4 | Entries per activation buffer |
| --- | ---: | ---: | ---: | --- | --- | ---: |
| Conv benchmark | 216 | 8 | 1,984 | 2 / 4 / 8 | 1 / 2 / 4 | 792 |
| Simple MNIST | 54,152 | 18 | 433,792 | 4 / 8 / 16 | 1 / 2 / 4 | 6,272 |
| MNIST | 421,408 | 234 | 3,378,752 | 8 / 16 / 32 | 2 / 4 / 8 | 25,088 |

P=2/4 have exactly 4/8 activation-bank instances across both buffers. P=1 keeps
its original pair of tensor memories. No complete Conv parameter ROM is copied
inside a lane, and no operator/MAC/quantization implementation is changed.

P=8 has structural elaboration coverage, not the same functional or routed
acceptance as P=1/2/4. The existing two-buffer single-chain/batch-one limitations,
scalar Softmax normalization groups, operand FIFO head blocking, and collisions
between divergent taps in one parameter bank remain. No new cross-transaction
coalescer, arbitrary memory crossbar, activation architecture, clock exception,
quantization change, retraining, bitstream or board programming is introduced.

## Parameter timing investigation

The initial implementation closes full MNIST at P=2/4 with WNS +0.274/+0.029 ns,
but the P=4 path exposes an avoidable new dependency. It starts at the banked
executor's stage-state register, passes stage/reset eligibility, round-robin
selection, the selected weight-address mux and its broadcast comparator, and
ends at Conv2 lane 1's DSP clock-enable pin. The path has ten logic levels
(including two CARRY4s), 9.586 ns data delay and 6.930 ns routing.

The final source compares lane addresses before selecting a winner, then selects
the corresponding broadcast mask with one-hot grants. No register, ROM address,
priority, acceptance event or response latency changes. Four initial/final
cycle-by-cycle grant/output/traffic fingerprints match exactly under independent
stalls and channel changes (`parameter-trace-comparison.json`). Stage/model cycle
and numerical comparisons are repeated. Initial RTL, source and route evidence
remain in `fpga/`, `source-initial/`, `route/` and `mnist-route/`; final evidence
uses `static-fpga/`, `static-route/` and `static-mnist-route/`.

The initial P=2 full-model worst path is in existing Linear logic: its accumulate
state decodes `parameterProgress.valid`, enabling the partitioned address counter
and its implementation-created replicas. It has one LUT level, 9.773 ns data
delay and 8.994 ns routing, including a 559-load enable net. This maps to
`operators.Linear`'s consume notification and `LaneLinear`'s address update,
which are unchanged by Conv replication. The matched preceding P=2 worst path
was in pooling/activation response control; physical redistribution changes the
limiting path. No unrelated arithmetic redesign or timing exception is used.

## Final full-model routing

Final MNIST production routes meet 100 MHz with all intended board constraints.
P=1 reuses the matched prior checkpoint/reports because its normalized production
RTL is identical; P=2/4 are new routes of the final source:

| P | LUTs | FFs | BRAM tiles | DSPs | WNS / TNS (ns) | WHS / THS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 1,595 | 1,252 | 131 | 19 | +0.626 / 0 | +0.051 / 0 |
| 2 | 3,710 | 4,145 | 142 | 36 | +0.724 / 0 | +0.035 / 0 |
| 4 | 8,208 | 5,597 | 164 | 72 | +0.120 / 0 | +0.037 / 0 |

Compared with the matched Linear-milestone baselines:

| P | LUT delta | FF delta | BRAM delta | DSP delta | Prior → final routed WNS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 0 | 0 | 0 | 0 | +0.626 → +0.626 |
| 2 | +266 | +454 | +1.5 | +8 | +0.565 → +0.724 |
| 4 | +2,112 | +1,514 | +4.5 | +24 | +0.147 → +0.120 |

Replicated Conv/ReLU/requantization chains and shared parameter-bank selection
cost additional arithmetic/control resources; small bank rounding adds BRAM.
These resource costs accompany 1.82×/3.45× whole-model improvement over those
same-P baselines, with unchanged logical storage and exact results.

The parameter timing change improves initial-to-final MNIST WNS
+0.274 → +0.724 ns at P=2 and +0.029 → +0.120 ns at P=4. LUT counts change
3,904 → 3,710 and 8,178 → 8,208; FF counts change 4,141 → 4,145 and
5,605 → 5,597. BRAM/DSP counts and every measured execution/traffic event remain
identical. Source register boundaries are unchanged; physical optimization can
replicate registers. The final limiting paths move away from the new parameter
broadcast comparator:

- P=2: fabric `writeHead` through write retirement/full-queue replacement
  readiness to queued write-data register enable; 8.819 ns data delay, eight
  logic levels and 6.726 ns routing. This is the existing
  `BankedActivationMemory` write-grant/retirement/acceptance dependency.
- P=4: Conv2 dispatcher's metadata dequeue pointer through response acceptance,
  fabric read-slot reuse/request readiness and reservation to lane 2's traversal
  input-channel counter clear; 9.375 ns data delay, eleven logic levels and
  7.329 ns routing. The endpoint is an FDRE synchronous reset pin implementing
  the window-boundary counter clear, not a new asynchronous reset domain.

P=4 retains only 0.120 ns of margin, slightly below the matched +0.147 ns
baseline. It is accepted against the unchanged 10 ns target after source-level
path investigation and complete timing checks; no higher-frequency robustness
claim follows. Slack-derived same-clock Fmax estimates are recorded separately
in `acceptance.json`, not presented as measured operating frequencies.

All setup/hold/pulse-width failing endpoint counts and TNS/THS/TPWS are zero.
Pulse-width slack is +4.500/+3.750/+3.750 ns. All routable nets are fully routed,
with no routing errors, unclocked registers, unconstrained internal endpoints or
combinational/latch loops. Clock interaction, CDC, exceptions, DRC, methodology,
effective XDC and critical-path reports are retained. There are no bus-skew
constraints or added timing exceptions.

The reports retain missing RESET/UART delay and configuration-voltage warnings,
RAM/DSP pipeline advisories, and RAM asynchronous-control advisories
(`REQP-1839/1840`). The latter also cover reset-gated shared Conv ROM address
selection. The original wrapper still asserts model reset asynchronously and
releases it through two flops. Conv ROMs are read-only; reset suppresses grants
and cancels operands, so old responses are discarded until a fresh enabled
read. Activation ownership is invalidated and live tensor locations are loaded
or rewritten before reuse. No DRC waiver or weakened constraint was added.
These digital reset/ownership checks and internal clock closure do not validate
external I/O timing, analog reset assertion behavior or physical board operation.

`acceptance.json` records the final six benchmark/model routing configurations,
266 distinct successful Scala cases, unchanged input identities, trace/cycle
equivalence and all closure gates. Repeated diagnostic/model runs are not added
to that count. The final standalone paths are `route/p1` and `static-route/p2,p4`;
the final MNIST paths are the matched `build/parallel-linear/mnist-route/p1` and
`static-mnist-route/p2,p4`. Initial routes remain available for comparison.
