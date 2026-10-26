# Hardware architecture

See [training](training.md) for artifacts, [testing](testing.md) for references and checks,
and [FPGA operation](fpga.md) for the board boundary. Archived reports linked below
provide historical measurements; this document describes the current source.

## Flow and source boundaries

PyTorch → quantized ONNX → extracted `artifacts/<quantized-name>/model.json` and parameters → Scala model loading → execution planning → Chisel modules → FPGA RTL.

Paths below are relative to `src/main/scala/` unless stated otherwise.

| Responsibility | Source entry points |
| --- | --- |
| Train, quantize, export, extract | `training/{train,quantization,export}.py`, `extract/` (repository root; `training/extract.py` is a compatibility entry point) |
| Parse model data, infer shapes, resolve parameters | `model/ModelLoader.scala`, `ModelInference.scala`, `ModelNode.scala`, `QuantizedModel.scala` |
| Derive tensor layouts, access patterns, stages, storage capacity | `generator/ExecutionPlan.scala`, `NodeSemantics.scala` |
| Schedule stages and own shared tensor lifetimes | `generator/ModelExecutor.scala`, `BankedModelExecutor.scala` |
| Connect scalar chains, traversal and output addresses | `generator/ExecutionStage.scala`, `BankedExecutionStage.scala`, `BufferedConvStage.scala`, `BankedReadDispatcher.scala`, `HardwareTensor.scala` |
| Instantiate supported operators and validate their attributes | `generator/NodeBuilder.scala` |
| Computation and fixed-point arithmetic | `operators/`, `operators/common/`, `config/HardwareConfig.scala` |
| Tensor storage and RAM resources | `memory/`, `src/main/resources/` (repository root) |
| Address generation and traversal | `control/AccessPattern.scala`, `WindowControl.scala`, `SequentialTraversal.scala`, `PoolControl.scala`, `LaneTraversal.scala`, `ConvLaneTraversal.scala`, `BufferedConvControl.scala` |
| Stream and memory interface contracts | `interfaces/Interfaces.scala`, `stream/TensorStream.scala` |
| Model interface and FPGA/UART integration | `top/ModelTop.scala`, `top/FPGATop.scala`, `fpga/` |
| Software reference behavior | `verification/reference/`, `verification/generate_reference.py` (repository root) |

## Current execution constraints

- `ExecutionPlan` requires one input/output, batch size 1, and a single live tensor chain. Branches and skip connections require tensor-lifetime allocation beyond the current two-buffer scheme.
- Each stage contains a memory-backed or sequential operator followed by compatible element-wise operators. `ModelExecutor` shares two activation tensor memories and switches ownership after the stage completes its final write.
- Parallelism must be a positive power of two. P=1 retains the original scheduler; P=2/4/8 run independent scalar Conv/Linear/MaxPool/sequential chains with shared partitioned banks. `config.mk` still defaults to P=1. The earlier direct-window P=8 implementation had exact MNIST and focused protocol coverage, but failed routed 100 MHz setup timing; see [P=8 validation](archive/parallel-p8-validation.md). Buffered Conv and pipelined Linear require their own physical implementation evidence. Higher powers remain structural elaboration coverage only.
- Softmax retains one complete scalar chain per stage in banked configurations, reported explicitly during elaboration. It must retain complete normalization groups. Unsupported scalar operator attributes still fail the existing validation rather than silently changing arithmetic.
- P=1 convolution stages share a scalar `WindowControl`. Banked scalar fallbacks use their original traversal with reserved activation responses. Banked Conv uses `BufferedConvControl`; other parallel traversal uses `LaneTraversal`.
- Default activations/weights are signed INT8; biases/accumulators are INT32. Preserve quantization, rounding, shapes, and stream handshake semantics across hardware and software references.

Operators implement computation; scheduling, storage ownership, and traversal belong to their existing modules. When adding an operator, inspect extraction, model parsing, `NodeSemantics`, `NodeBuilder`, and software references for the required integration points. Use existing operator and generator tests as patterns.

`operators.Conv(taps)` and `operators.Linear(inFeatures)` are independently usable
scalar arithmetic cores with external `ScalarParameterResponse` inputs. A matching
weight, and bias for a first operand, must arrive one cycle after input acceptance.
Both cores accept one operand per clock when output capacity is available and
retain synchronous parameter responses if an operand stalls. Linear exports its
input-acceptance position as `LinearParameterProgress`; its weight and bias-neuron
addresses advance on accepted input, allowing consecutive neurons without a
mandatory drain pause. With no stalls, the last operand drains in two clocks.
`generator.StoredConv` and `StoredLinear` own the P=1 parameter ROMs and global
parameter traversal; Linear's acceptance-based progression also applies at P=1.
`NodeBuilder` uses those compatibility adapters. Banked scalar lanes use shared external parameter delivery rather than
replicating these full-ROM adapters.

`BankedReadDispatcher` reserves operand capacity before accepting traversal
requests into a two-entry queue. Its enqueue availability uses registered
occupancy, with no combinational path from fabric readiness back to lane address
capture. Request metadata travels in the same queue and moves to the response
metadata FIFO only when the fabric accepts its request. A full queue resumes
reservation one cycle after a slot frees; otherwise enqueue and dequeue can run
every cycle. Reset cancels queued requests, metadata and operand reservations.

Banked Conv uses `BufferedConvStage` with unchanged scalar `operators.Conv`
cores. Lane l owns output channels l, l+P, ...; spatial positions are processed
in row-major order. `BufferedConvControl` refills only missing input rows into
`memory.ConvWindowStorage`, streams synchronous cached tap reads through a reserved
operand queue, and broadcasts each tap across a group of output channels. Each
lane acknowledges a tap independently; the queued operand and metadata remain
stable until every active recipient accepts it. Uneven groups mask absent
channels, including C_out<P.

The cache has kernel-height row slots plus one spare, each retaining all input
channels and partitioned by column for P-wide refill writes. Tagged rows support
padding, stride and channel-spaced input storage without duplicating the input tensor.
Padding is generated locally. Cached tap reads can issue every clock, including
across output-channel groups and spatial positions, without preparing a complete
window snapshot first. A separate refill engine prefetches the next output row's
missing input rows into slots outside the current kernel-height range. Slot tags
become valid only after the row's final response commits. This hides row refill
when it finishes in time; startup, insufficient refill bandwidth, and output
backpressure can still introduce waits. Low output-channel counts can leave MAC
lanes idle. Simulation throughput does not establish FPGA timing.

Weights/biases remain uniquely partitioned by output channel modulo P. Each active
lane reads its own ROM on scalar acceptance, preserving the one-cycle parameter
response contract. Results carry channel/spatial destination addresses through
per-lane queues and the existing physical write-commit barrier. P=1 retains
`StoredConv` and `WindowControl`. `ConvLaneTraversal` and `ConvParameterDelivery`
retain the earlier direct-window path and focused component coverage; archived
[parallel Conv](archive/parallel-conv.md) measurements describe that earlier path,
not the buffered scheduler.

`generator.LaneWork`, `LaneOutput`, `LaneOutstanding`, and `LaneCompletion` are
elaboration/reference contract descriptions only. They distinguish logical output
identity from physical destination, lane-local final from tensor final, and write
enqueue from commit. Their completion barrier requires every lane's chain and
transactions to drain and every expected output to commit. They do not instantiate
controllers or alter today's P=1 stage scheduling. See
[scalar parameter delivery](archive/scalar-parameter-delivery.md) for verification evidence.

`memory.BankedActivationMemory` provides a separate foundation with P scalar banks
(or P/2 dual-port banks) per activation buffer, reserved and ordered read responses, conflict
arbitration, addressed writes and physical commit accounting. P must be a power
of two; the logical capacity remains unchanged. The P>1 executor uses this fabric;
its variable-latency protocol is separate from `TensorReadPort`. See
[banked activation memory](archive/banked-activation-memory.md) for ownership, reset,
compatibility and verification contracts, and
[parallel scalar execution](archive/parallel-scalar-execution.md) for lane integration,
fallbacks, measured cycles and routed benchmark results.

`Requantize` is a self-contained scalar operator with an elastic input buffer and an arithmetic register stage. It owns requantization arithmetic and aligned tensor metadata directly; any future parallel replication belongs above the scalar operator.

## Ping-pong execution

The following describes the retained P=1 path. Banked execution applies the same
stage plan and whole-buffer ownership, with the separate physical commit barrier
and lane-local final flags described in [parallel scalar execution](archive/parallel-scalar-execution.md).

`ExecutionPlan` groups operators during elaboration. `ModelExecutor` elaborates an `ExecutionStage` for every group and activates one stage at a time. The active stage traverses the current source tensor and writes only the final operator's complete result to the destination:

```
MemA -> Conv -> ReLU -> Requantize -> MemB
MemB -> MaxPool -> MemA
MemA -> Linear -> Requantize -> MemB  (Flatten is a logical view of MemA)
```

`MemoryHandler` changes source-memory selection only when it accepts the final chained output write. The next stage launches after that completion. Operators within a stage connect directly through `TensorStreamPort`; existing arithmetic, rounding, saturation, registers and backpressure remain inside their operators. Requantize retains its elastic input and arithmetic registers. A stage resets its operators while inactive and waits for pipeline drain and final write acceptance before completing. Convolution's destination address counter advances on the final stream's accepted writes, so its channel spacing remains aligned through an element-wise tail.

At the shared-memory boundary, a stage's destination-storage configuration is separate from its per-beat traversal-read and output-write transactions. `MemoryHandler` owns ping-pong selection, storage clearing, and RAM response handling; traversal produces requests and execution stages produce output beats.

`NodeSemantics.capability` is the central composition contract:

| Capability | Operators | Planning rule |
| --- | --- | --- |
| Memory-backed | Conv, Linear, MaxPool, Softmax | Start a new stage; supply the operator's traversal. Softmax needs three source passes. |
| Element-wise | ReLU, Requantize, Tanh | Append to a preceding non-layout stage, or start a sequential-only stage. Preserve row-major element order, shape, `laneValid` and `last`; bit width may change. |
| Logical view | Flatten, Reshape | Preserve element order and physical storage; retain a stored compaction stage when a consumer cannot traverse that layout. |

Grouping preserves node and quantization order without fusing numerical operations. Compatible views join a producer's stream tail; initial views describe the loaded input before the first real operator. A model consisting only of views drains its loaded input without launching a stage or swapping memories. Element-wise operators can chain across views, retaining each operator's registers, intermediate rounding, saturation and zero points.

`control.StorageLayout` is the elaboration-time physical counterpart of `ReadLayout`: packed storage or channel blocks with explicit element count and stride. `StagePlan.inputStorage` and `outputStorage` describe stored edges independently of logical `TensorLayout` shape. Conv retains its original addressed writes through view/element-wise tails; other stored stages write packed results. The executor uses the planned layout for each reader and final output drain, rather than inferring it from the previous stage's logical shape.

Packed views preserve addresses for all supported consumers. Spaced flat readers, including Linear's repeated feature sweeps, use registered physical addresses with constant increments at block boundaries. Window and grouped readers retain a conservative one-physical-block-per-logical-channel rule. Planning looks through potential element-wise/view tails to the next memory-backed consumer; an incompatible view retains a stored compaction pass. View-only prefixes and final outputs are supported. See [tensor views](archive/tensor-views.md) for rules, validation and measured results.

Only model input and stage outputs contribute to activation storage width. Internal accumulators retain their original widths even when all stored tensors are INT8. Capacity still includes convolution channel spacing. Chaining can therefore reduce storage width, but BRAM savings depend on actual synthesis mapping; it does not change memory banking or parameter storage.

Set `-Dnn2hl.chainOperators=false` to retain one stored stage per operator, or `-Dnn2hl.eliminateViews=false` to keep shape copies with ordinary operator chaining enabled. `ExecutionPlan.build` and `ModelExecutor` also accept explicit arguments for tests. Incompatible capabilities retain a stored boundary. No runtime layout or chain selection is generated. After the final stage, the executor drains the current source memory through the model output interface.

## Supported operators and FPGA interface

The Scala loader accepts Conv, Linear (extracted ONNX Gemm), Flatten, MaxPool, Reshape, Softmax, Tanh, and explicit signed-INT8 Requantize transitions. Conv/Linear metadata expands fused ReLU and requantization into separate execution nodes. Extraction retains changed activation Q/DQ formats as ordered Requantize nodes, including around shape-only operators; identical formats add no stage. These transitions reuse existing traversal, memory ownership and integer arithmetic, with input-zero-point subtraction before scaling when needed. This does not establish asymmetric Conv/Linear support. Extraction also recognizes Add, LeakyRelu, Sigmoid, and standalone Relu, which the Scala loader does not accept as model node types. Extraction success alone does not establish hardware support. In particular, `small_resnet` requires Add and residual branches beyond the current executor. Attribute and shape restrictions are enforced in `ModelLoader`, `ModelInference`, and `NodeBuilder`.

`compile-model` emits `ShengtengMiniTop` around internal `FPGATop` and
`ModelTop`. Board clock/reset ownership, UART transport and pin constraints are
authoritative in [FPGA operation](fpga.md). Model-only simulation does not exercise
that physical boundary.

`generator/LinearParameterBanks.scala` partitions Linear weights/biases at elaboration and supplies dedicated scalar-lane feeders. `LaneTraversal` repeats complete feature sweeps; the existing dispatcher broadcasts and retains activation responses. See [parallel Linear](archive/parallel-linear.md) for assignments, capacity checks, cycle measurements and routed timing.

## Stream and memory contracts

`TensorStreamPort` carries signed lane data, `laneValid` and tensor-final `last`.
A beat transfers only on `valid && ready`; data and metadata must remain stable
while stalled. Lane-local completion is distinct from the one tensor-final
output. `TraversalStreamPort` adds traversal boundary metadata so arithmetic
accepts the matching activation/parameter transaction. Reset cancels outstanding
work; tests must verify clean restart rather than accepting stale outputs.

P=1 uses the existing synchronous TensorMemory/read-response path. P>1 uses two
activation buffers with P scalar banks each, or P/2 dual-port banks when
`nn2hl.dualPortActivation=true`. Bank is the address's low bank-count bits and
row is the remaining address. In dual-port mode the two lane halves use separate
ports of each bank. `BankedActivationMemory` reserves ordered transaction
slots, arbitrates conflicts and handles variable-latency responses. A write
queue's acceptance is not physical commit. Stage completion waits for every
expected destination write to commit, lane pipelines and outstanding reads to
drain; only then may whole-buffer ownership switch. Do not apply scalar fixed
read-latency assumptions to the banked interface.

Parameter HEX data initializes synchronous `ParameterMemory` resources.
`StoredConv`/`StoredLinear` preserve the scalar read pipeline. Banked Linear
partitions neuron weights/biases across lanes; Conv parameter delivery partitions
by output channel, broadcasts identical reads and arbitrates divergent requests.
Parameter requests follow accepted scalar work so values align with the existing
one-cycle response/hold contract. Constant geometry is elaborated in Scala;
runtime address updates and storage enables remain explicit hardware behavior.

`memory.ParameterMemory` bounds each inferred ROM bank to 4,096 words. Larger
initialization files are sliced, without padding or modifying the model files,
into content-addressed HEX under `generated/parameters/rom/`. Each
`ParameterMemoryBank` uses the synchronous enabled resource in
`src/main/resources/ParameterMemory.v`. The bank tag is captured on the same
edge as the enabled read; a combinational mux selects the bank response. There
is no additional read cycle, and disabled banks/tag retain the output. This
prevents deep 7-series hard cascades whose common address pins Vivado can
incorrectly connect to separate register replicas (REQP-1962). The rule applies
to all models and lane counts; it is independent of tensor/parameter lane banking.

## Quantization and numerical limits

The production flow uses signed INT8 activations/weights and INT32 bias and
accumulation. Conv/Linear multiply quantized operands directly, consistent with
symmetric QAT; arbitrary asymmetric input/weight zero points are not established
as supported. Software handlers accumulate in INT64 then cast to INT32, while
hardware uses finite signed widths. ReLU clamps at zero, MaxPool selects integer
values, and views preserve order.

Requantize subtracts input zero point, multiplies by a fixed-point scale, rounds
runtime products to nearest/ties-even, adds output zero point and saturates.
Changed Q/DQ formats remain explicit ordered conversions, including around views;
relabeling metadata or combining conversions can change rounding/saturation.
Requantize owns its two elastic register stages; parallel replication belongs
above the scalar core. Softmax retains full normalization groups, quantized
exponentials and rounded integer normalization; Tanh uses a hardware lookup table.

`NumericalPrecision` and `NodeBuilder` pass precision into each operation.
`REQUANTIZE_FRACTIONAL_BITS=32` and `SOFTMAX_FRACTIONAL_BITS=24` are shared defaults
for Python and forked Scala tests/generation. Matching flags do not eliminate
algorithmic differences: NumPy uses ties-even for constant construction whereas
Scala `Math.round` uses half ties toward positive infinity; Tanh's software and
lookup-table paths also differ. Bias representation and Softmax reciprocal
approximation can produce exact ONNX differences. Large arbitrary precision is
not guaranteed by the current Long-based constant construction.

Hardware/reference comparisons remain exact. No tolerance or universal ONNX
equivalence follows from sampled agreement; see [testing](testing.md) for oracle
policy and the archived [MNIST numerical observations](archive/mnist-numerical-validation.md).
