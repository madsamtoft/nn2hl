# Hardware architecture

Current source contracts are below; linked investigation reports retain historical
measurements. Artifact preparation belongs in [training](training.md#quantization-and-artifact-identities),
reference policy in [testing](testing.md#references-and-software-oracles), and board
integration in [FPGA operation](fpga.md#build-identity-ordering-and-programming).

## Flow and source boundaries

PyTorch → quantized ONNX → `artifacts/<quantized-name>/model.json` and parameters
→ Scala loading/planning → Chisel modules → FPGA RTL.

Paths are relative to `src/main/scala/` unless marked repository root.

| Responsibility | Source entry points |
| --- | --- |
| QAT/export/extraction | `training/{train,quantization,export}.py`, `extract/` (root); `training/extract.py` is a compatibility entry point |
| Model parsing, shapes, parameters | `model/ModelLoader.scala`, `ModelInference.scala`, `ModelNode.scala`, `QuantizedModel.scala` |
| Layouts, access patterns, stages, capacity | `generator/SchedulingPlan.scala`, `NodeSemantics.scala` |
| Stage scheduling and tensor lifetimes | `generator/ModelExecutor.scala`, `BankedModelExecutor.scala` |
| Stage connections and output addresses | `generator/StageScheduler.scala`, `BankedStageScheduler.scala`, `BufferedConvStage.scala`, `BankedReadDispatcher.scala`, `HardwareTensor.scala` |
| Operator construction/attribute validation | `generator/NodeBuilder.scala` |
| Arithmetic | `operators/`, `operators/common/`, `config/HardwareConfig.scala` |
| Tensor/parameter RAM | `memory/`, `src/main/resources/` (root) |
| Traversal | `control/AccessPattern.scala`, `WindowControl.scala`, `SequentialTraversal.scala`, `PoolControl.scala`, `LaneTraversal.scala`, `ConvLaneTraversal.scala`, `BufferedConvControl.scala` |
| Interfaces | `interfaces/Interfaces.scala`, `stream/TensorStream.scala` |
| Model/FPGA/UART integration | `top/ModelTop.scala`, `top/FPGATop.scala`, `fpga/` |
| Software references | `verification/reference/`, `verification/generate_reference.py` (root) |

Operators own computation; traversal, storage ownership and scheduling stay in
their listed components. New-operator integration can involve extraction, model
parsing, `NodeSemantics`, `NodeBuilder` and references; change only required layers.

## Current execution constraints

- `SchedulingPlan` requires one input/output and batch size 1. Scalar and banked
  execution support a live A/B chain plus one nonoverlapping residual Skip tensor. Projection
  branches must fit one stored stage (one head plus activation/requantization
  and views). Other branch graphs require a tensor-lifetime allocator.
- Banked residual execution replicates scalar Add lanes and pairs A/B and Skip
  operands using separate physical layouts. Mirrored saves commit to both
  destinations; Skip-only projections retain A/B ownership.
- P is a positive power of two and bounds compute replication. `config.mk`
  defaults to P=1, retaining its scheduler/cycles. Banked execution uses scalar
  Conv/Linear/MaxPool/sequential chains with partitioned banks. Zero-work lanes
  are omitted, but original lane IDs and P still determine assignment stride,
  global memory/packets and Conv refill; see [Phase B](adaptive-parallelism-phase-b.md).
- Banked Softmax retains one complete scalar chain per stage, reported during
  elaboration; normalization groups cannot be split. Unsupported attributes fail
  validation without substituting different arithmetic.
- P=1 Conv uses `WindowControl`; banked Conv uses `BufferedConvControl`. Other
  parallel traversal uses `LaneTraversal`; scalar fallbacks retain their traversal
  and reserved activation responses.
- Simulation/structure does not establish physical support. The earlier direct-window
  P=8 design failed routed 100 MHz setup timing despite exact functional tests;
  [its validation](archive/parallel-p8-validation.md) does not describe today's
  buffered scheduler. Current measured configurations and limits are recorded in
  the [Small ResNet investigation](../investigations/small-resnet-parallel-20261121/REPORT.md).

## Ping-pong execution

`SchedulingPlan` groups operators at elaboration. P=1 `ModelExecutor` instantiates
an `StageScheduler` per group and activates one at a time:

```text
MemA -> Conv -> ReLU -> Requantize -> MemB
MemB -> MaxPool -> MemA
MemA -> Linear -> Requantize -> MemB  (Flatten is a logical view of MemA)
```

Only a stage's final result is stored. `MemoryHandler` owns memory selection,
clearing and RAM responses; traversal requests and output writes are separate
from destination-storage configuration. It changes source selection after
accepting the final chained output write, then launches the next stage. Stages
reset operators while inactive and wait for pipeline drain/final-write acceptance.
The banked path retains whole-buffer ownership with the physical commit barrier
in [activation banking and completion](#activation-banking-and-completion).

For residual Add, the planner materializes the named identity tensor and mirrors
its committed writes into an optional Skip bank. A projection writes only Skip,
including its final quantization, leaving A/B ownership and layout intact for
the main branch. Both destinations complete on the final accepted write. Add
reads A/B and Skip in one transaction; their traversals advance together but use
separate physical addresses when channel spacing differs. Held RAM responses
retain both operands under backpressure. Skip lifetimes cannot overlap.

Direct `TensorStreamPort` connections retain each operator's registers,
backpressure and numerical operations. Grouping never fuses rounding, saturation
or zero-point conversions. Conv's destination counter advances on final-stream
accepted writes, preserving channel spacing through element-wise tails.

### Capabilities and grouping

`NodeSemantics.capability` is the composition contract:

| Capability | Operators | Planning rule |
| --- | --- | --- |
| Memory-backed | Conv, Linear, MaxPool, Softmax, Add | Start a stage with matching traversal; Softmax uses three source passes; each scalar Add lane pairs A/B and Skip |
| Element-wise | ReLU, Requantize, Tanh | Append to a non-layout stage or start a sequential-only stage; preserve row-major order, shape, `laneValid` and `last`; width may change |
| Logical view | Flatten, Reshape | Preserve order/storage; retain stored compaction when the consumer cannot traverse the layout |

Compatible views join a producer's tail; initial views describe loaded input.
Element-wise chains may cross views without changing node/quantization order.
View-only models drain loaded input without launching stages or swapping buffers.

Set `-Dnn2hl.chainOperators=false` for one stored stage per operator, or
`-Dnn2hl.eliminateViews=false` for shape copies with chaining enabled.
`SchedulingPlan.build`/`ModelExecutor` also accept explicit test arguments.
Incompatible capabilities keep a stored boundary; no runtime chain/layout
selection is generated. Final drain reads the current source buffer.

### Storage layouts and views

`control.StorageLayout` is the physical counterpart of `ReadLayout`: packed
storage or channel blocks with explicit element count/stride.
`StagePlan.inputStorage`/`outputStorage` describe stored edges independently of
logical `TensorLayout`. Conv retains addressed writes through view/element-wise
tails; other stored stages write packed results. Readers and final drain use
planned storage, not the previous stage's logical shape.

Packed views preserve addresses for all supported consumers. Spaced flat readers,
including Linear's repeated feature sweeps, use registered physical addresses
and constant increments at block boundaries. Window/grouped readers require one
physical block per logical channel. Planning looks through element-wise/view
tails to the next memory-backed consumer; incompatible layouts keep a compaction
pass. View-only prefixes/final outputs work. [Tensor-view evidence](archive/tensor-views.md)
retains detailed rules and measurements.

Only model input and stored stage outputs determine activation width; accumulators
retain their original widths even with INT8 storage. Capacity includes Conv channel
spacing. Chaining can reduce width, but BRAM savings require synthesis evidence;
it does not change banking or parameter storage.

## Supported operators and FPGA interface

| Layer | Support |
| --- | --- |
| Scala model nodes | Conv, Linear (ONNX Gemm), Add within supported residual plans, Flatten, MaxPool, Reshape, Softmax, Tanh, explicit signed-INT8 Requantize |
| Extraction-only node types | LeakyRelu, Sigmoid, standalone Relu; extraction success does not establish hardware support |

Conv/Linear metadata expands fused ReLU/requantization into separate execution
nodes. Changed activation Q/DQ formats become ordered Requantize nodes, including
around views; identical formats add no stage. They reuse existing traversal,
ownership and integer arithmetic with input-zero-point subtraction when needed.
This does not establish asymmetric Conv/Linear support. Residual branches must
fit the single-Skip lifetime and projection-stage limits above. `ModelLoader`, `ModelInference` and
`NodeBuilder` enforce attributes/shapes.

`compile-model` emits `ShengtengMiniTop → FPGATop → ModelTop`. Board clocks,
reset, UART and pins belong to [FPGA integration](fpga.md#build-identity-ordering-and-programming);
model-only simulation does not exercise that boundary.

### Rectangular convolution

Conv and MaxPool use independent kernel heights, widths and strides, including
singleton axes. Conv requires unit dilation, one group and symmetric padding
within each axis (top equals bottom, left equals right). MaxPool supports
independent padding on all four sides.

The scalar controller loads separate terminal tap coordinates and precomputed
address increments for each stage. The parallel row cache keeps one slot per
kernel row and reads kernel columns in order within each row. Parameter ROM
addressing and MAC termination use `IC × KH × KW` taps in ONNX weight order.
The watchdog uses the same dimensions to estimate work.

The SMS input occupies 20,480 signed bytes, the largest stored tensor in this
chain. The model has 6,784 INT8 weights and 26 INT32 biases. The longest
reduction has 640 products, giving a conservative pre-bias magnitude bound of
10,485,760 for signed INT8 operands. The largest absolute quantized bias in the
one-epoch test export was 64,375, leaving ample INT32 headroom. Flatten preserves
element count. The banked scheduler selects lanes with nonzero assigned work,
which permits a final Linear with only two outputs.

## Stream and memory contracts

### Stream acceptance and reset

`TensorStreamPort` carries signed lane data, `laneValid` and tensor-final `last`.
Transfer occurs only on `valid && ready`; stalled payload/metadata stays stable.
Lane-local completion differs from tensor-final output. `TraversalStreamPort`
adds boundaries aligning activation/parameter transactions. Reset cancels
outstanding work; restart must not accept stale outputs.

### Activation banking and completion

P=1 retains synchronous `TensorMemory` responses. P>1 has two activation buffers,
each with P scalar banks or P/2 true dual-port banks when
`nn2hl.dualPortActivation=1` (power-of-two P>=2). At every P, the host input
starts in A and each buffer is sized for its largest scheduled tensor. Skip-only
stages leave A/B ownership intact. Bank uses the low bank-count address bits, row the
remaining bits. Each lane half uses a separate port of each dual-port bank.

`BankedActivationMemory` reserves ordered transaction slots, arbitrates conflicts,
accepts addressed writes and accounts for physical commit. Responses have variable
latency, separate from `TensorReadPort`; scalar fixed-latency assumptions do not
apply. Queue acceptance is not commit: every expected destination write, lane
pipeline and outstanding read must
drain before stage completion/whole-buffer ownership switches. Detailed ownership,
reset and compatibility evidence is in [banked memory](archive/banked-activation-memory.md);
[parallel scalar execution](archive/parallel-scalar-execution.md) retains lane/cycle results.

Residual plans add one banked Skip tensor using the fabric's single-buffer mode.
A replacement fill blocks Skip reads until all writes commit. Mirrored writes
retain independent acceptance flags, and stage completion waits for both
destinations. A Skip-only projection configures and writes only Skip. Add reserves
one paired operand entry per lane, independently issues primary/Skip requests,
then joins their ordered responses into the existing operand FIFO entry. Its
second traversal uses `skipStorage` and advances with the primary traversal at
reservation. Both operands remain aligned during stalls and partial-pair reset;
queue depths and scalar arithmetic latency are unchanged.

`generator.LaneWork`, `LaneOutput`, `LaneOutstanding` and `LaneCompletion` describe
elaboration/reference contracts: logical output vs physical destination, lane-final
vs tensor-final, enqueue vs commit. They do not instantiate controllers or change
P=1 scheduling; [parameter-delivery evidence](archive/scalar-parameter-delivery.md)
records their verification.

### Dispatcher reservations

`BankedReadDispatcher` reserves operand capacity before capturing traversal into a
two-entry queue. Enqueue availability uses registered occupancy, cutting the
fabric-ready → lane-address path. Packet and metadata queue together; metadata
moves to the response FIFO only when the fabric accepts the request. A full queue
resumes reservation one cycle after a slot frees; otherwise enqueue/dequeue can
proceed each cycle. Reset cancels requests, metadata and reservations.

The fabric owner passes its read reservation capacity through the stage to the
dispatcher. Metadata enqueues on read acceptance and dequeues on response
acceptance, so its occupancy cannot exceed that capacity. Oversized metadata
queues shrink to the smallest power of two strictly greater than the reservation
capacity. This headroom preserves simultaneous full-fabric retirement/refill
with the metadata queue's non-pipelined full behavior. Smaller queues retain
their existing capacity: enlarging them would change reachable full-queue
backpressure and throughput. The packing queue and lane operand queues lie
outside this interval and retain their separate capacity/credit rules.

### Automatic architectural pipelining

`PIPELINING=0` disables optional boundaries. With `PIPELINING=1`,
`config.MemoryPipelining` builds a version 32 plan from elaborated geometry.
P=1 retains the scalar path. The board sidecar `memory-pipeline.json` records
the active fabric networks in `structures`. For each network, `levels` lists
the number of outputs registered concurrently at each clock, in data-flow
order. `inputs` is the input count for selection/reduction, the work count
for independent parallel groups or the target copy count for distribution.
`radix` bounds each group or branch. Depth is the length of `levels`.
For example, a 16-lane priority selector with radix eight has levels
`[2, 1]`. Two independent groups of eight have levels `[2]`.

The top-level `stage_count` sums the levels in `structures`. The
`read_schedule` records overlap and the distribution of duplicate-address
decisions inside classification. The request fans out to initialization and
classification concurrently. Preparation waits for initialization, the
port decode and all representative copies. The tag and port selection trees
can overlap by `tag_overlap` clocks before their results meet at the final
broadcast mask. A multilevel completion tree reduces the cleared issue mask
while RAM data returns. If the RAM path is longer, `completion_alignment`
delays just the slot's completion bit until the last word has been assembled.
Slot reuse clears both partial reductions and this bit. Single-level
completion and the bypass path use the arrival mask directly.
Verification asserts that every lane has arrived before delivery capture.

`depth` is the maximum additional path latency after overlap. It excludes
the mandatory request, synchronous RAM and assembly clocks. A conflict-free
enabled read appears after three clocks plus `additional_read_latency` when
the head is free. An uncontested write commits after one clock plus
`additional_write_latency`. Padding can bypass RAM. Arbitration, conflicts,
queue occupancy and stalls can increase observed latency. No internal level
creates a new reservation. The FPGA identity checker validates network shapes,
latencies and capacity and rejects stale versions for fresh builds.

| Boundary | Selection / retained contract |
| --- | --- |
| Traversal to banked requests | Existing two-entry packing queue, always present; per-lane operand credit spans reservation to scalar acceptance |
| Fabric requests/returns | Existing geometry-based initialization, classification, bank eligibility, RAM-return capture and response delivery; every internal stage stays within the four fabric reservations |
| Conv BRAM to MAC | Every Conv registers the operand, weight, bias and flags together after synchronous parameter return, independently of memory pipelining |
| Add operands / requantized results | Existing aggregate-width rules select paired Add operands and local result registers independently |
| Shared requantization | One fall-through output slot per shared pipeline when pipelining is enabled, with no added unstalled latency |
| Stage packet to fabric | Enabled at requested P>=16 for nonempty stage plans; one-cycle forward latency and two shared packet slots, with registered-occupancy admission |
| Stage control | Existing registered active/running/start selection when multiple stages total more than 128 scalar instances |
| Lane control | Enabled at P>=16 within stages with more than eight actual lanes; groups follow original lane IDs divided by eight, including pruned/tail assignments |

When read classification stores per-port lane eligibility and the row is wider
than a lane index within a port, each lane records the local index of the
first enabled occurrence of its full address in that port half. A winning
representative's own index is its tag. Selection can therefore start before
the other lanes' tags are ready. The final candidate compares the winning
index with those tags and broadcasts only to pending lanes on that port.
The registered distribution branches decode bank prefixes, so each copy
serves a distinct range of ports and unused copies can be removed.

The six-level selection budget allows up to eight inputs per priority and
payload selection group. Each registered read subtree holds its winner and
advances only when selected by its parent. In a multilevel tree, leaf masks
contain the first enabled occurrence of each full address within the port
half. When classification is selected, the first-occurrence flags are saved
there and distributed in groups of up to eight ports. The final candidate
expands to all matching pending lanes, including duplicates in other groups.
Return data is replicated by slot and, above the 8192-connection budget per
group, by lane range. Slot-local partial completion reductions clear on reuse.
Initialization groups operate concurrently at the 480-term budget.

With registered write eligibility, admission partitions each slot's unissued
lanes by physical port. Partial winners carry address, data, lane and whether
another eligible lane remains. The prepared token clears on command reservation
and slot replacement. Conflicting writes refill at
`write_candidate_refill_interval`, covering the candidate tree, any partial
completion reductions and one reservation update. Other slots prepare in
parallel. Only physical writes update the committed count. Final completion
travels with the command that actually retires the packet.

Stage output packets already carry addresses, data, masks and `last`. Enabled
high-P delivery adds primary/Skip destination flags and selects payload with
producer-local packet validity. A valid packet must belong to the running
stage (checked by assertion); `stageRunning` is no longer a write-payload select
or capture enable. One shared two-entry queue with lockstep slices of up to 16 lanes
cuts both forward delivery and combinational fabric-ready feedback. Its second
entry holds the one-cycle stopping allowance; no per-stage wide queues are added.
Initial tensor loading uses this same ingress queue, adding one forward clock
there too and keeping load/execute selection upstream of fabric capture.
Mirrored packets retain independent destination acceptance until both halves
transfer; later packets cannot overtake a partially accepted head.

Delivery slots are upstream of fabric admission. Each fabric still reserves at
most four writes from acceptance to physical commit; dispatcher metadata and
operand credits retain their existing bounds. At most seven packets can occupy
the stage output register, delivery queue and a destination fabric together
(1+2+4). No reservation can be reused early. The executor's selected drain
condition includes delivery emptiness and still waits for every destination's
physical completion before transferring A/B or Skip ownership.

Local group controls distribute synchronized reset release and start in a
tree of at most eight branches per register, with at most eight lanes per
leaf. The architectural control latency reports the deepest stage. Each
stage instantiates only its occupied groups.
Shared request and packet owners cancel immediately on stage/hardware reset;
lane groups finish invalidation one edge later, before their delayed start can
resume execution. Cores, lane traversals, result queues and address/count state
use the corresponding local scope. Group active, start and MAC ownership
registers receive preservation attributes to prevent equivalent-register merging from
recreating the flat control net. Bank ownership, dispatcher credits and shared
stage state retain their original immediate resets. Fabric read/response muxes
and shared queue admission remain global control consumers.

Payload reset removal is independent of pipeline selection: Conv bias/result
metadata, Linear bias, requantization metadata and Softmax output payloads are
initialized before valid/FSM ownership exposes them. Fabric needed/arrived and
write remaining/unissued masks initialize at reservation/preparation and are
unobservable without slot/candidate ownership. Hardware reset and per-inference
restart invalidate ownership; neither clears activation RAM. Valid bits, FSMs,
pointers, counts, credits, reservations and arithmetic accumulators retain reset.

The shared delivery queue stores two complete packets. Preserving group roots
can limit physical optimization. The [structural pipeline comparison](structural-memory-pipelining.md)
records the routed baseline and first structural version separately from the
revised read schedule.

### Scalar cores and parameter delivery

Banked Conv and Linear select their shared MACs with registered ownership from
accepted stage launch through completion. Where lane controls are grouped, each
group has its own preserved copy of the stage selection.

Banked execution shares requantization across mutually exclusive stages. Each
logical lane shares its first requantizer with the first in other stages, its
second with their second, and so on. Consecutive conversions in one stream
therefore remain independent. Only active lanes participate. A position used by
one stage keeps its dedicated constant multiplier, as does scalar execution.

On accepted stage launch, the executor selects the owning stream and the
requantizer captures any varying scale multiplier, zero points and signed
saturation limits. The shared input sign-extends to the widest participating
input. When all input zero points are zero, ordering the operands by width can
reduce the multiplier size. In that case the input registers capture the wider
operand on one port and the narrower on the other, whether the wider value is
the activation or the scale multiplier. This preserves all signed bits.
The two elastic slots hold the operands and full product, with rounding and
saturation after the product register. The selected stream retains ownership
through stalls until stage completion, when both slots must be empty. Reset
cancels both slots and clears ownership. Optional result delivery registers
remain in each stage after the conversion.
With pipelining enabled, a shared output skid slot holds the first stalled
result, mask and final flag. Its occupancy controls the arithmetic pipeline's
ready signal. This cuts the return path from the stage ready mux into Conv
replay. Reset discards a held result and stage completion requires an empty slot.

Timing-oriented residual Add captures primary and Skip operands, mask and last
together before arithmetic when the active instances' aggregate input width is
at least 256 bits. This elastic input slot adds one clock, retains one pair while
the output stalls, and resets its ownership with the stage. P=1 and disabled
pipelining retain the original path; the board sidecar records `operand_delivery`.

`operators.Conv(taps)`/`Linear(inFeatures)` take external `ScalarParameterResponse`.
A matching weight, plus bias on the first operand, arrives one cycle after input
acceptance. Conv holds responses; Linear retains capture/commit/drain and exports
`LinearParameterProgress` feature/consume events.

Scalar and banked Conv register the operand and flags together with the selected
live or saved ROM response before the MAC. The register holds all fields through
stalls, and reset clears its valid bit. Without stalls, Conv accepts one tap per
clock and presents each result three clocks after accepting the final tap.

`generator.StoredConv`/`StoredLinear` own P=1 parameter ROMs/global traversal without
extra registers or address changes; `NodeBuilder` uses these adapters. Banked
lanes share external delivery instead of replicating full-ROM adapters.
`LinearParameterBanks` partitions neuron weights/biases with dedicated lane feeders;
`LaneTraversal` repeats complete feature sweeps and the dispatcher broadcasts/holds
activation responses. Conv parameters partition by output channel. Direct-window
Conv delivery broadcasts identical reads/arbitrates divergent requests; current
buffered Conv gives active lanes unique channel-partitioned ROMs. Requests follow
accepted scalar work and preserve response/hold alignment. Geometry is elaborated;
address updates and storage enables remain explicit hardware.
[Parallel Linear](archive/parallel-linear.md) retains assignments/capacity/timing evidence.

### Buffered Conv cache and snapshot ownership

`BufferedConvStage` keeps scalar Conv arithmetic. Lane l owns channels l, l+P, ...;
positions traverse row-major. `BufferedConvControl` refills only missing rows in
`memory.ConvWindowStorage`, with kernel-height tagged slots holding all input
channels and column banks for P-wide refill. Tags support stride, padding and
channel-spaced storage without tensor duplication; padding is generated locally.

Two register snapshots separate next-window preparation from replay. Row refill
and local synchronous cache reads remain exclusive; local reads return one cycle
later and padding follows the same metadata pipeline. Publish an entry only after
its final capture. Replay broadcasts the complete input-channel/kernel reduction
across output-channel groups; data/metadata stays stable until every active lane
accepts. Absent channels, including C_out<P, are masked; zero-work MAC chains are
omitted. Results retain destination addresses through lane queues and commit barriers.

Preparation can overlap replay of the other entry. Release requires accepted final
tap of the final group. When automatic pipelining selects replay delivery, the
first tap selection captures all required snapshot data before ownership
transfers. Higher levels select from registered partial operands. Identity
and validity follow every level. The final selector shares a register with
the broadcast roots. A separate stopping slot absorbs the last accepted token
on a stall and freezes all earlier levels while full. Capacity is the total
forward depth plus one, independent of the number of broadcast copies. Each lane
still accepts the registered token independently, and parameter reads follow that
lane's acceptance. A pending token prevents stage drain. Registered entry
ownership prevents MAC-ready feedback
into cache addressing; a release on the final-capture edge still takes `waitFree`.
At the snapshot footprint budget, each command tree branches to at most
16 registered children per level. Each leaf drives at most 16 taps with local
valid/index/data. Publication waits for the final physical register write;
drain includes both response and command ownership. Payloads need no reset when
their ownership is invalid. Buffered Conv result-address products and sums use
`USE_DSP=no` in timing-oriented mode, reserving DSP resources for arithmetic
without changing address widths, values, latency or operation order.
P=1 retains `StoredConv`/`WindowControl`; `ConvLaneTraversal`/`ConvParameterDelivery`
retain direct-window component coverage. The [snapshot](buffered-conv-snapshot-optimization.md),
[overlap](buffered-conv-overlap-optimization.md) and
[handover](buffered-conv-handover-optimization.md) reports document successive changes;
older [parallel Conv](archive/parallel-conv.md) measurements describe the direct-window path.

The [timing-first investigation](../build/timing-first-20261122/REPORT.md) records
the selection budgets, full pipeline metadata and physical limits. Its selected
P16 dual-port fabric reuses request storage before range/padding initialization,
uses local candidate validity, and admits reads from registered occupancy.
That historical configuration added three read clocks and two write clocks.
Response reservations remain owned until consumption; physical write completion
still precedes dependent execution and buffer reuse. The paired-Add and
empty-only response-capture experiments are not selected.

### Parameter ROM partitioning

`ParameterMemory` initializes synchronous enabled resources from HEX and bounds
each ROM bank to 4,096 words. Larger files are sliced without padding/model-file
changes into content-addressed `generated/parameters/rom/` HEX. Each
`ParameterMemoryBank` uses `src/main/resources/ParameterMemory.v`; its tag captures
on the enabled-read edge and a combinational mux selects the bank response.
There is no extra read cycle; disabled banks/tag hold output. This avoids deep
7-series hard cascades where Vivado can connect common addresses to separate
register replicas (REQP-1962). It applies to every model/P independently of
activation or parameter-lane banking.

## Quantization and numerical limits

| Operation | Integer behavior |
| --- | --- |
| Conv/Linear | Signed INT8 operands, INT32 bias/accumulation; direct quantized multiplication assumes symmetric QAT. Arbitrary asymmetric input/weight zero points are not established |
| ReLU / MaxPool / views | Clamp at zero / select integer values / preserve order |
| Requantize | Subtract input zero point, fixed-point multiply, nearest/ties-even runtime rounding, add output zero point, saturate |
| Add (scalar core per lane) | Center both signed INT8/16/32 operands, multiply by their own scale/output-scale ratios, widen and sum, round once ties-even, add output zero point and saturate; fused ReLU clamps at output zero point |
| Softmax / Tanh | Full-group quantized exponentials and rounded integer normalization / hardware lookup table |

Software Conv/Linear accumulates in INT64 then casts to INT32; hardware has finite
signed widths. Explicit Q/DQ conversions cannot be merged or replaced with
metadata relabeling without potentially changing rounding/saturation. Requantize
owns an elastic input buffer and arithmetic register stage, including aligned
metadata. The banked executor plans sharing per lane and position.

`NumericalPrecision`/`NodeBuilder` pass operation precision. Shared Python/forked
Scala defaults are `REQUANTIZE_FRACTIONAL_BITS=32`, `SOFTMAX_FRACTIONAL_BITS=24`.
Matching settings do not remove algorithmic differences: NumPy constructs constants
with ties-even, Scala `Math.round` rounds half ties toward positive infinity;
Tanh software/LUT paths differ, and bias/Softmax reciprocal approximations can
differ exactly from ONNX. Long-based constant construction does not guarantee
arbitrary precision. Hardware/reference comparisons stay exact; sampled agreement
is not universal ONNX equivalence. See [oracle policy](testing.md#references-and-software-oracles)
and [numerical observations](archive/mnist-numerical-validation.md).
