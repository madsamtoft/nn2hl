# Banked scalar-lane execution

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

This records the sequential/MaxPool integration milestone. The subsequent
[parallel Linear milestone](parallel-linear.md) replaces the Linear fallback
described below; the earlier cycle/timing tables remain historical evidence.
The subsequent [parallel Conv milestone](parallel-conv.md) also replaces the Conv
fallback, retaining the same dispatcher, addressed results and commit barrier.

`ModelExecutor` selects its implementation at elaboration. P=1 retains the
original `MemoryHandler`, shared convolution controller, stages and timing
boundaries. P>1 selects `BankedModelExecutor`: one shared activation fabric with
P partitioned banks per ping-pong buffer. P must be a positive power of two.
P=1/2/4 have functional coverage; P=8/16 have structural elaboration coverage.

## Supported stages and fallbacks

`BankedExecutionStage` instantiates P independent `ExecutionStage(..., 1, ...)`
chains for ReLU, Requantize, Tanh, materialized shape operations and MaxPool.
Compatible element-wise/view tails are replicated with their head. Arithmetic,
rounding, intermediate widths, scalar registers and operator handshakes are
unchanged. `NodeBuilder` still constructs scalar operators; it receives no
vector arithmetic interface.

Conv, Linear and Softmax heads instantiate one complete scalar chain, including
their compatible tails. Elaboration prints the requested P, actual instance
count and fallback operator for every stage. They use the same shared activation
banks as parallel stages. Conv/Linear retain exactly one existing weight/bias ROM
pair per stage, not one pair per lane. Softmax retains its complete multi-pass
normalization groups. These fallbacks establish functional mixed execution,
not parallel Conv/Linear/Softmax throughput or timing closure of a large model.

## Work, responses and output identity

Lane l owns complete logical outputs l, l+P, ... via `LaneWork`; an empty lane
receives no operand and never starts its scalar chain. Each active lane's last
flag marks its own final result. Global tensor-final is generated separately
after every expected result has entered the addressed write path.

`control.LaneTraversal` generates each lane's sequential addresses or complete
MaxPool windows. Pool coordinates start at the lane's constant first output.
Incrementing by P uses constant coordinate steps and row/channel carries;
registered physical addresses advance with constant corrections. There is no
runtime divide/modulo. Padding requests remain active but disable RAM and return
the signed minimum. Packed and planned channel-spaced layouts, including retained
shape aliases and explicit compaction stages, follow the existing stage plan.

`BankedReadDispatcher` snapshots eligible lanes into a registered sparse request
packet. Lane identity is the fixed packet position; ordered transaction metadata
allows the opaque fabric tag to remain zero. Reservation advances traversal and
consumes a lane credit; banked request
acceptance is a later, separate event. A FIFO stores first/endGroup/lane-final
metadata for each accepted transaction. Ordered tagged fabric responses enter
independent scalar operand FIFOs. A credit remains reserved until that scalar
operator accepts its operand, guaranteeing room for every returning response.
The implementation uses eight credits per lane and four fabric transactions.
No lane waits for another lane's operator-ready signal. Memory transactions can
still experience FIFO head blocking inside the shared fabric.

Each lane tracks its next logical output outside arithmetic, increments by its
assignment stride only on scalar output acceptance, and associates the physical
destination with that result in a two-entry FIFO. A registered write packet can
collect any subset of ready lane results. Its addresses and data remain stable
under fabric backpressure. The global last packet is determined by the total
number of captured results, independent of which lane finishes last. This allows
independent lane progress without imposing output production order. Final model
output is gathered from memory in tensor order with prefix masks and a single
final last, including partial groups.

Queues have registered occupancy and no fall-through ready paths. A separate
restart state follows final output acceptance; restart does not combinationally
depend on the fabric response-valid signal. Between models, the banked path may
backpressure input while restarting ownership and configuring the next load.
The retained P=1 path remains immediately reusable at its existing boundary.

## Completion and reset

These events are distinct: work reservation, fabric acceptance, response capture,
scalar input acceptance, scalar result acceptance into an addressed FIFO, write
packet acceptance, and physical RAM commit.

`BankedExecutionStage.drained` requires all expected results captured, no pending
write packet/result FIFO, no busy scalar chain and no dispatcher reservations or
metadata. It does not mean physical commit. The executor keeps the selected
stage active until the fabric completion pulse, which follows every physical
write and accepted read response. It asserts that the stage has drained at that
point. Only then may the next stage launch. The new source ownership and the
banked completion notification are visible together.

Global reset cancels traversal, requests, response metadata, operand/result
queues, scalar state, counters and tensor ownership. RAM is not erased. A fresh
input load establishes new ownership before reuse. Repeated models and reset
while responses/writes are pending are covered. Only the active stage is released
from reset; all other scalar chains remain inactive.

## Functional evidence and cycles

Evidence lives under `build/parallel-execution/`, based on revision
`58991f7` plus the banked-foundation working changes. Saved reference manifests,
generated FPGA RTL identities, logs, reports and checkpoints identify the tested
configurations; model training and existing reference regeneration were not used.
The new benchmark has its own reproducible synthetic ONNX and references.

The final affected 21-suite run passed 136 tests: banking, lane dispatch, traversal,
planner, scalar parameter-address fingerprints, chaining, quantization, tensor
views and fallback operators. Its three write-saturation cases verify all
257 destination addresses exactly once at P=1/2/4, held packet stability, final
last and complete drain under 530/306/194 stalled-write clocks respectively.
CI suite discovery and the six CI-infrastructure Python tests also passed.

Tests cover uneven workloads, empty assignments, independent lane stalls,
ordered response metadata, duplicate broadcast, bank conflicts, padded and
rectangular pooling, channel-spaced layouts/compaction, reset during pending work,
and repeated execution. A stalled lane 0 did not prevent other lanes draining;
the integrated broadcast test used 10 physical reads for 18/36 scalar operands
at P=2/4. Verification-only traffic/credit diagnostics are absent from production
FPGA designs.

The following fixed-workload measurements use the same input and expected integer
outputs for every P, no injected input/output stalls, and two repeated models:

| Workload | Boundary | P=1 | P=2 | P=4 |
| --- | --- | ---: | ---: | ---: |
| 257-element ReLU → Requantize → view → Tanh → Requantize | Stage clocks | 262 | 143 | 79 |
| Same sequential chain | Model clocks | 779 | 409 | 217 |
| 105-element input, 63 padded MaxPool windows → quantized tail | Stage clocks | 508 | 238 | 126 |
| Same pooling chain | Model clocks | 679 | 331 | 177 |

Stage clocks run from stage-start notification to committed stage-finish
notification. Model clocks include input loading, stage execution and output
gather, excluding the test's initial idle clock. Repeated runs match. Pooling
stage speedups are 2.13×/4.03×; sequential stage speedups are 1.83×/3.32×. The
pooling improvement also reflects overlapping traversal/response buffering; P=1
deliberately retains its old scheduler. These are measured implementation
comparisons, not a claim that only replicated arithmetic caused the speedup.

Pool lanes accepted 192/186 input taps at P=2 and 96/96/96/90 at P=4, producing
32/31 and 16/16/16/15 outputs. Scalar operand acceptance per lane-clock, including
padding taps, was 79.4%/75.0%; the sequential chain reached 89.9%/81.3%. Pool requests encountered
6/8 accepted transactions with conflicting distinct addresses, 0/1 fabric read
stall clocks and no write stalls in this unstalled benchmark. Injected external
stalls change model clocks but preserve stage clocks and exact results. The
foundation suite separately exercises fully conflicting write packets.

## Reproducing the routed benchmark

`parallel_pool_int8` is a synthetic Q/DQ ONNX graph built through the existing
`ci.generate_models.Graph` and extractor, without changing extraction code:

```python
from pathlib import Path
from ci.generate_models import Graph
from extract.pipeline import extract_model
g = Graph([1, 3, 5, 7], 1 / 32)
g.op("MaxPool", "pool", kernel_shape=[3, 2], strides=[2, 1], pads=[1, 1, 1, 0])
g.quantize("pool_format", 1 / 16)
g.op("Tanh", "tanh")
g.quantize("tanh_format", 1 / 64)
g.op("Flatten", "flat", axis=1)
g.quantize("output_format", 1 / 32)
p = Path("artifacts/parallel_pool_int8.onnx")
g.save(p, [1, 63])
extract_model(p, p.with_suffix(""))
```

Generate two integer references with `verification/generate_reference.py`, model
`parallel_pool_int8`, tests 2, seed 42 and fractional precision 32/24. Both vectors
match original ONNX at all 63 outputs. Use `top.ModelTopTest` at P=1/2/4 with those
saved vectors. It reports actual first-transaction cycles 680/332/178, including
the initial idle clock; following transactions take 679/333/179 because banked
restart/configuration can backpressure the next input. This differs deliberately
from the table's explicitly settled repeated-model measurement boundary.

Emit `top.FPGATop parallel_pool_int8 <P> 100000000 115200` with verification
disabled. Route through the existing project/synthesis helpers using normal
synthesis, `opt_design`, `place_design`, `phys_opt_design`, `route_design`, six
threads, `xc7a200tfbv484-1`, Vivado 2026.1 build 6511674 and the unchanged board
XDC/10 ns clock. The saved `route.tcl` writes reports/checkpoints without producing
a bitstream or programming hardware. Route evidence includes effective XDC,
utilization, setup/hold, critical paths, route status, methodology, CDC and DRC.

The logical activation capacity is 105 signed INT8 entries per buffer at every
P: P=2 depths 53/52; P=4 depths 27/26/26/26. Exactly 2P bank instances elaborate;
no complete activation tensor is copied per lane. Small bank arrays can map to
distributed RAM while P=1's retained memories use BRAM. Queue registers and RAM
granularity are additional physical resources, not additional logical tensors.

Final routed results for this fully supported benchmark:

| P | LUTs | FFs | BRAM tiles | DSPs | Setup WNS / TNS (ns) | Hold WHS / THS (ns) |
| ---: | ---: | ---: | ---: | ---: | --- | --- |
| 1 | 400 | 268 | 1 | 0 | +1.417 / 0 | +0.154 / 0 |
| 2 | 1,057 | 772 | 0 | 0 | +2.641 / 0 | +0.060 / 0 |
| 4 | 2,350 | 1,332 | 1 | 0 | +0.800 / 0 | +0.035 / 0 |

All setup/hold/pulse-width failing-endpoint counts are zero; pulse-width margins
are +4.500/+3.750/+3.750 ns. All routable nets are routed without errors, with no
unclocked registers, unconstrained internal endpoints or combinational loops.
Existing missing RESET/UART input/output delays and CFGBVS/CONFIG_VOLTAGE warnings
remain. This establishes constrained internal 100 MHz timing for this benchmark,
not external I/O timing or physical board operation.

Synthesis explicitly reports all four/eight activation arrays as distributed RAM
at P=2/4, rounded to 64/32 rows per bank. The P=4 BRAMs belong to the arithmetic
stage's inferred lookup ROMs, not replicated activation tensors. Queue/selection
logic raises LUT/FF cost substantially for this small tensor; capacity invariants
do not imply constant physical resource use.

The first P=4 implementation failed with WNS -2.054 ns and TNS -44.183 ns.
Its critical path ran from `fabric.readHead` through rotating dynamic Vec reads,
binary slot/lane selection and duplicate-mask generation back to `needed`: 12
logic levels, 12.010 ns data delay. The final fabric computes candidate addresses
and duplicate masks statically per slot, selects the oldest slot with circular
one-hot priority, and clears pending work directly from that mask. No register
boundary or physical RAM read latency changed. Five original/candidate physical
cycle/address trace fingerprints match exactly at P=1/2/4, including conflicts,
broadcast, ring wrap and stalls (`arbitration-trace-comparison.json`).

The final P=4 worst path moves to `writeHead` → destination-bank write address:
six levels, 9.169 ns data delay. Routed LUTs fall from 2,585 to 2,350 while FFs
remain 1,332. Initial and final routes, generated RTL and checkpoints are kept in
separate directories. Final timing comes from `route/p1`, `route/onehot-p2` and
`route/onehot-p4`; the failed `route/p4` is retained as diagnostic evidence.

## Existing-model compatibility

All saved-vector comparisons passed exactly. After the timing change, P=2/4
complete models were rerun and retained the same cycle counts:

| Model | P=1 retained baseline | P=2 mixed execution | P=4 mixed execution |
| --- | ---: | ---: | ---: |
| MNIST | 4,701,797 | 4,668,544 | 4,656,586 |
| Simple-MNIST | 157,659 | 157,285 | 157,087 |

These include the existing model-test setup/input/compute/output boundary. Each
uses its existing vector and matching manifest, precision 32/24, with unchanged
model/ONNX/parameter identities. P=1 production SystemVerilog for both models is
identical to the saved pre-integration RTL after removing only source comments
and assertion source-line numbers. Arithmetic sources/resources and external
constraints are unchanged. This preserves the current P=1 hardware cones and
cycle baseline without another full-model route.

Production MNIST P=2/4 RTL has exactly 4/8 activation banks with 25,088 signed
INT8 entries per buffer, unchanged from the P=1 plan; the banks have 12,544/6,272
rows each. All configurations retain eight learned parameter-ROM instances
(two Conv and two Linear weight/bias pairs). Structural evidence is in
`mnist-bank-and-parameter-structure.json`. P=2/4 MNIST/simple-MNIST resource use
and routed timing were not measured. Their modest cycle scaling reflects scalar
Conv/Linear/Softmax stages, not an unsupported claim of parallel MAC execution.
The historical MNIST weight identity differs from the current available model,
as documented in the foundation milestone; its older resource/WNS figures are
not used for the benchmark's before/after comparison.

## Remaining dependencies

Parallel Linear/Conv need independent output-work and parameter-address feeders,
shared parameter bandwidth/broadcast or partitioning, response reservations and
alignment before dispatch to the existing scalar cores. Instantiate scalar cores,
not P copies of the stored full-ROM adapters. Whole reductions stay within one
lane; no vector MAC or reduction tree is needed. Conv also needs output-channel
and physical-layout work assignment with window/parameter alignment.

Softmax remains scalar unless separate complete normalization groups can be
assigned independently. Large-model routed timing, scaling beyond P=4, parameter
bandwidth and BRAM granularity remain separate acceptance work. Cross-transaction
read coalescing and per-lane fabric response delivery can reduce head blocking;
they are deferred. No external constraints or numerical operators changed.

The subsequent [parallel Linear milestone](parallel-linear.md) enables P independent scalar Linear cores and partitioned external parameter memories. The fallback and cycle tables above record the earlier milestone and are retained as historical evidence.
