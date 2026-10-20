# Parallel scalar Linear execution

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Power-of-two P assigns output neuron `o` to lane `o % P`. Each lane contains
one unchanged `operators.Linear`, including its original scalar MAC, accumulator,
bias capture, pipeline and backpressure registers. Each reduction consumes
features in original order; results keep their original logical addresses.
P=1 retains `StoredLinear` and the original executor, ROM enables, address cones,
operator chaining and cycle boundary. The subsequent [parallel Conv milestone](parallel-conv.md)
replaces the Conv fallback; measurements below retain their original identity.

## Work and activation delivery

`StagePlan.laneWork` describes complete outputs `lane, lane+P, ...`.
`LaneTraversal` repeats the input sweep for each assigned neuron, marks the first
and final features, and marks only the lane's final reduction as `last`. Empty
lanes never start and allocate no parameter ROM. Tails still use the existing
scalar `ExecutionStage` chain, including explicit Requantize and shape aliases;
stored stages remain selectable through the existing chaining/view switches.

The existing `BankedReadDispatcher` reserves eight operands per lane, snapshots
eligible lanes into a request, and retains first/endGroup/lane-final metadata
until the variable-latency activation response returns. Equal input addresses
within a request broadcast through the existing 2P activation banks. Independent
operand FIFOs retain a stalled recipient's activation without blocking another
lane's scalar acceptance. A lane can progress to later features/neurons while
another stalls. Divergent addresses can require additional reads or serialize
within an activation bank; no cross-transaction coalescer or crossbar was added.

Channel-spaced feature sweeps use the planned block/stride mapping. A new
15-feature, block-5/stride-8 test exposed a dropped address carry in
`LaneTraversal.physical`; its addition now retains the carry before assigning to
the capacity-sized address. The original P=1 traversal is unchanged.

Per-lane addressed result FIFOs and the existing write packet path restore
logical output destinations. Lane-local final flags never determine the global
final packet. Completion still requires scalar/dispatcher/result drain and the
fabric's final physical write commit before changing tensor ownership.

## Parameter capacity and response contract

`LinearParameterBanks.partition` operates at elaboration. Weight bank b contains
only neurons `b, b+P, ...`, in original feature order:

```
bank = o % P
row  = (o / P) * inputFeatures + feature
bias row = o / P
```

Populated weight depths sum to `outputFeatures * inputFeatures`; bias depths sum
to `outputFeatures`. There is no rounded logical padding and no full parameter
copy per lane. An empty bank emits no ROM. Content-addressed two's-complement
hex files live under `generated/parameters/linear/`; simulator and Vivado use
those same files. Existing artifacts, weights, bias values and quantization are
unchanged. The Vivado project helper registers generated partition files.

`LaneLinear` owns one scalar core and its external partitioned weight/bias ROM
pair. Its weight address increments by one on the existing consume notification,
keeping carry logic off the ROM-enable acceptance cone. Bias row increments on
scalar result acceptance. Each lane is statically connected to its own bank:
parameter-bank contention is impossible under this assignment, including when
lanes accept different features simultaneously. No arbitration or response FIFO
is needed on this dedicated boundary.

ROMs enable only on scalar activation acceptance, after all activation response
latency and buffering. Weight and first-feature bias arrive exactly one clock
later at the unchanged core's accumulate state. Independent stalls never advance
another lane's parameter address or read a parameter early. Reset cancels the
core and both feeder counters together; ROM contents are retained.

## Verification and measurement

Evidence is retained under `build/parallel-linear/`. The final affected regression set passed 167 tests in 22 suites, including all 23 new Linear cases; CI suite discovery and all six CI-infrastructure Python tests passed. The input identity manifest
covers every existing model artifact and reference vector before verification.
No existing model was trained, re-extracted or given regenerated references.

Focused tests cover P=1/2/4, singleton/non-divisible feature counts, output counts
below/equal/above P, signed extremes and INT32 wrap, repeated models, independently
stalled parameter consumers, delayed activation responses, channel-spaced
addresses, held final writes, reset during pending work, explicit Requantize tails,
stored tails and partition reconstruction. Structural CHIRRTL checks cover P=2/4/8,
empty lanes, P scalar cores, exactly 2P activation banks, parameter row totals,
absence of `StoredLinear` copies and absence of runtime divide/remainder.
Existing dispatcher tests additionally stall one broadcast recipient while other
lanes finish; existing fabric tests cover bank conflicts and delayed physical
final commit/ownership changes.

`StageMeasurements` emits counters only with verification enabled. Stage cycles
run from stage-start to physical stage-finish; lane acceptance utilization is
accepted input features divided by P times stage cycles. This scalar Linear
accepts at most one feature every two clocks. A roughly 50% acceptance fraction
therefore corresponds to nearly full scalar arithmetic throughput. P=1 physical
read/stall fields are unavailable (printed as zero); its accepted-input counts
and stage cycles are measured. Parameter conflicts are structurally zero.

The standalone fixed-input test uses 63 features and 32 outputs, with a chained
Requantize/ReLU tail and two identical runs per P:

| P | Stage cycles | Model cycles | Stage speedup | Model speedup | Physical activation reads | Accepted features |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 4,099 | 4,197 | 1.00 | 1.00 | unavailable | 2,016 |
| 2 | 2,060 | 2,116 | 1.99 | 1.98 | 1,008 | 2,016 |
| 4 | 1,036 | 1,068 | 3.96 | 3.93 | 504 | 2,016 |

There are no activation conflicts or read/write stalls in this benchmark.
P=2/4 input acceptance utilization is 48.93%/48.65%; scalar outputs are evenly
split 16/16 and 8/8/8/8. These are complete neurons, with no internal MAC lanes.
Model clocks exclude the test's initial idle clock and include load/gather.

The routable benchmark is separately reproducible with
`python3 -m verification.benchmarks.parallel_linear`. It uses the same dimensions
and a supported synthetic Q/DQ Linear/ReLU graph. Generate two integer references
with seed 42, fractional precision 32/24, then run saved node/model references at
each P. Both vectors match original ONNX exactly. It uses its own parameter
identity; its cycle and timing evidence must be identified separately from the
standalone fixture. Production RTL uses verification disabled, 100 MHz and
115200 baud. Routing uses the existing board XDC, `xc7a200tfbv484-1`, six threads,
normal synthesis, opt/place/phys-opt/route, with no bitstream or programming.

## Parallel Conv dependencies

These dependencies describe this milestone's starting point and are implemented
in the subsequent [parallel Conv milestone](parallel-conv.md).

Conv still needs output-channel/window work assignment and external parameter
partitioning that accounts for spatial reuse, followed by operand/weight/bias
alignment and conflict-safe delivery. Its reductions must remain in one scalar
lane and preserve channel-spaced destinations. Reuse the activation reservation,
result-address and global commit mechanisms implemented here. Softmax remains
scalar unless complete independent normalization groups are available.

## Existing-model functional evidence

Simple MNIST passed all six saved node cases and its complete model at every P,
using its original one-vector manifest and identical parameters/precision:

| Boundary | P=1 | P=2 | P=4 |
| --- | ---: | ---: | ---: |
| Chained Linear stage, start to physical finish | 108,183 | 54,102 | 32,466 |
| Complete model, existing test boundary | 157,659 | 103,195 | 81,361 |
| Linear physical activation reads | unavailable | 27,040 | 16,224 |
| Scalar input feature acceptance fraction | 49.99% | 49.98% | 41.64% |

The Linear stage improves 2.00×/3.33×; model speedup is 1.53×/1.94×. Ten neurons
split 5/5 or 3/3/2/2: at P=4 neuron load balance limits useful lane occupancy to
83.33%. Scalar Conv remains about 48,686 stage clocks in both banked versions,
so total-model scaling is further limited by that fallback. Neither banked
Linear case encountered activation-bank conflicts or read/write stalls.

An isolated archive of the starting source revision generated both P=1 model
FPGA designs with the exact current model artifacts and production configuration.
Both SystemVerilog files match after removing only source locations/comments;
`p1-rtl-comparison.json` records the comparison. Older saved simple-MNIST RTL had
different requantization constants and was rejected as an identity-matched
baseline. Historical MNIST routed metrics are likewise not used as a fresh
before/after comparison without matching identities.

## Emitted storage structure

The saved production FIRRTL hierarchy was traversed from `FPGATop`, counting
instances rather than module definitions. Every used ROM file was decoded and
each Linear bank pair compared to its original weight/bias slice. Results are
in `structure.json`; P=1/2/4 parameter capacity is invariant:

| Model | INT8 weights | INT32 biases | Logical parameter bits | ROM instances P=1/2/4 | Linear cores P=1/2/4 |
| --- | ---: | ---: | ---: | --- | --- |
| Linear benchmark | 2,016 | 32 | 17,152 | 2 / 4 / 8 | 1 / 2 / 4 |
| Simple MNIST | 54,152 | 18 | 433,792 | 4 / 6 / 10 | 1 / 2 / 4 |
| MNIST | 421,408 | 234 | 3,378,752 | 8 / 12 / 20 | 2 / 4 / 8 |

Conv parameters remain in their single original ROM pair per stage. All banked
models have exactly 2P activation-bank instances; simple MNIST retains 6,272
INT8 entries per buffer and MNIST retains 25,088. Populated bank rows sum to the
original capacity. Empty Linear assignments allocate no weight or bias ROM.
No new division/remainder occurs in lane traversal or Linear feeders; existing
Softmax indexing is unchanged. Logical capacity does not imply unchanged physical
BRAM use: small parameter banks round to physical block sizes and each active
lane also adds its scalar pipeline and protocol queues.

## Routed Linear benchmark

The small supported benchmark was routed at P=1/2/4 before starting full MNIST
routing, using Vivado 2026.1 build 6511674 and the unchanged 10 ns board clock:

| P | LUTs | FFs | BRAM tiles | DSPs | Setup WNS / TNS (ns) | Hold WHS / THS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 289 | 290 | 1 | 2 | +3.311 / 0 | +0.073 / 0 |
| 2 | 902 | 790 | 2 | 4 | +2.350 / 0 | +0.058 / 0 |
| 4 | 2,120 | 1,390 | 4 | 8 | +0.877 / 0 | +0.046 / 0 |

All setup/hold/pulse-width failing-endpoint counts are zero; pulse-width slack
is +3.750 ns at every P. All routable nets are fully routed with no errors.
There are no unclocked registers, unconstrained internal endpoints or
combinational/latch loops. The existing missing RESET/UART I/O delays and
configuration-voltage warnings remain; this establishes constrained internal
100 MHz closure, not external I/O timing or a physical board test.

Critical paths change with the implementation:

- P=1: Requantize `integerReg[0]` to activation RAM write input, 6.356 ns data
  delay and ten logic levels (seven CARRY4s), WNS +3.311 ns.
- P=2: synchronized `modelReset` to fabric read-reservation register enable,
  7.074 ns data delay, five LUT levels, mostly routing, WNS +2.350 ns.
- P=4: fabric `remaining_0_0` through write-retirement/full-queue replacement
  readiness to queued-write data register enable, 8.788 ns data delay, seven LUT
  levels, 7.000 ns routing, WNS +0.877 ns. This maps to the existing
  `BankedActivationMemory` write-grant/retirement/acceptance path, not Linear MAC
  arithmetic. No memory-fabric redesign or added arithmetic pipeline was needed.

Routed hierarchy reports show each active P=4 Linear chain with two RAMB18s and
two DSPs; all eight parameter RAMB18s account for the four BRAM tiles. Small
activation banks map to distributed RAM. Fabric/queue/selection logic dominates
the small P=4 design (1,395 fabric LUTs); partition granularity and independent
pipelines explain the extra physical resources despite invariant logical
parameter/activation capacity. RAM output-register and DSP pipelining advisories
are retained with the reports; adding latency to silence them would change the
scalar response/timing contract.

The separate ONNX-backed saved-reference test measures first/repeated model
transactions at 4,198/4,197, 2,117/2,118 and 1,069/1,070 clocks for P=1/2/4.
These include the first idle clock and the existing immediate-restart boundary;
the stage cycles remain 4,099/2,060/1,036. Both vectors and every expanded node
match integer references exactly at every P.

## MNIST cycle results

All 16 expanded MNIST node cases and its complete model passed at P=1/2/4 with
the same saved seed-42 integer vector. The existing simple-MNIST vector remains
unseeded and was reused unchanged. Across these two models and the new benchmark,
all 84 saved-reference node/model test cases passed in nine model/P configurations.
Together with the affected standalone set, this gives 251 successful Scala cases
across distinct suite/configuration combinations. Repeated diagnostic runs are
not added to that count.

| MNIST boundary | P=1 | P=2 | P=4 |
| --- | ---: | ---: | ---: |
| Main Linear: 3,136 features × 128 neurons | 803,075 | 401,548 | 200,780 |
| Final Linear: 128 features × 10 neurons | 2,583 | 1,302 | 786 |
| Complete model, existing test boundary | **4,701,797** | 4,265,718 | 4,052,476 |
| Main Linear physical activation reads | unavailable | 200,704 | 100,352 |
| Final Linear physical activation reads | unavailable | 640 | 384 |

Main Linear speedup is 2.00×/4.00×, with 64/64 or 32/32/32/32 neurons per lane.
Its feature-acceptance utilization remains 49.98% at P=1/2/4, near the unchanged
scalar maximum of one feature every two clocks. Broadcast avoids 200,704 and
301,056 redundant physical reads at P=2/4. The final ten-neuron stage has 5/5 or
3/3/2/2 work, 49.16%/40.71% acceptance utilization and 1.98×/3.29× speedup.
Both Linear stages have zero observed activation conflicts, read stalls and
write stalls; parameter contention is structurally zero through exclusive banks.

Complete-model speedup is 1.10×/1.16×. The two banked Conv stages still cost
225,806 and 3,612,686 clocks at either P. Pooling reduces to 15,691/7,853 clocks
at P=2 and 7,851/3,931 at P=4, while Softmax remains scalar (420 banked clocks).
P=4 pool2 observes one read-backpressure clock and 3,136 conflicting accepted
requests; this does not imply a Linear parameter or arithmetic stall. These
serial stages and the uneven final neuron assignment explain non-scaling.

### Fresh full-model route baseline

Full MNIST routing started only after all three small benchmark routes passed.
All three fresh full-MNIST routes meet the unchanged 10 ns target:

| P | LUTs | FFs | BRAM tiles | DSPs | Setup WNS / TNS (ns) | Hold WHS / THS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 1,595 | 1,252 | 131 | 19 | +0.626 / 0 | +0.051 / 0 |
| 2 | 3,444 | 3,691 | 140.5 | 28 | +0.565 / 0 | +0.032 / 0 |
| 4 | 6,096 | 4,083 | 159.5 | 48 | +0.147 / 0 | +0.036 / 0 |

All setup, hold and pulse-width failing-endpoint counts are zero. Pulse-width
slack is +4.500/+3.750/+3.750 ns. All routable nets are fully routed, with zero
routing errors, no unclocked registers, unconstrained internal endpoints or
combinational/latch loops. Existing missing RESET/UART I/O delays and board
configuration-voltage advisories remain; no external I/O or board-operation
claim follows from these internal-clock results. Simple MNIST was functionally
verified and structurally audited, but was not separately routed in this change.

Full-model critical paths are:

- P=1: activation BRAM output to pool2 maximum-register enable, 9.079 ns data
  delay and five logic levels, WNS +0.626 ns.
- P=2: pool2 dispatcher operand-FIFO enqueue pointer through FIFO readiness,
  activation-response acceptance, read-slot reuse and response-register clearing,
  ending at a fabric result-register reset pin. The path has seven LUT levels,
  8.377 ns data delay and 6.922 ns routing, WNS +0.565 ns. Its reset pin implements
  slot-data clearing on acceptance, rather than a new asynchronous reset domain.
- P=4: main Linear lane 3's external parameter `address[15]` register to weight
  BRAM address input, 9.074 ns data delay with no intervening logic levels and
  8.618 ns routing, WNS +0.147 ns. The reduced margin is dominated by physical
  distribution of the partition's BRAM address, not new scalar MAC arithmetic.

P=4 closes with less timing margin and higher resources. Invariant logical
parameter capacity does not prevent BRAM rounding or extra protocol/arithmetic
state. The larger resource cost and 1.16× complete-model speedup are reported
alongside the nearly 4× main Linear speedup. No extra arithmetic stages, memory
response latency, timing exceptions, clock changes or alternate implementation
directives were introduced to obtain closure. These are new routes of the
recorded current artifacts, not substituted historical +0.560-ns results.

Conv's remaining parameter dependency is more complex than Linear's: different
spatial windows can reuse the same output-channel kernel. A future design must
choose channel/window assignments that preserve unique parameter capacity and
provide conflict-safe weight/bias broadcast or prefetch before scalar acceptance.
It must also add input-channel/kernel traversal while preserving each full
reduction, channel-spaced destinations and the existing global commit barrier.
Linear's statically exclusive neuron banks alone do not solve that shared-kernel
case. Softmax still requires complete normalization groups per scalar instance.
