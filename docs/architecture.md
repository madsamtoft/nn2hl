# Hardware architecture

See [training](training.md) for artifact preparation, [verification](verification.md) for correctness checks, and [testing](testing.md) for development test selection.

## Flow and source boundaries

PyTorch → quantized ONNX → extracted `artifacts/<quantized-name>/model.json` and parameters → Scala model loading → execution planning → Chisel modules → FPGA RTL.

Paths below are relative to `src/main/scala/` unless stated otherwise.

| Responsibility | Source entry points |
| --- | --- |
| Train, quantize, export, extract | `training/{train,quantization,export}.py`, `extract/` (repository root; `training/extract.py` is a compatibility entry point) |
| Parse model data, infer shapes, resolve parameters | `model/ModelLoader.scala`, `ModelInference.scala`, `ModelNode.scala`, `QuantizedModel.scala` |
| Derive tensor layouts, access patterns, stages, storage capacity | `generator/ExecutionPlan.scala`, `NodeSemantics.scala` |
| Schedule stages and own shared tensor lifetimes | `generator/ModelExecutor.scala`, `BankedModelExecutor.scala` |
| Connect scalar chains, traversal and output addresses | `generator/ExecutionStage.scala`, `BankedExecutionStage.scala`, `BankedReadDispatcher.scala`, `HardwareTensor.scala` |
| Instantiate supported operators and validate their attributes | `generator/NodeBuilder.scala` |
| Computation and fixed-point arithmetic | `operators/`, `operators/common/`, `config/HardwareConfig.scala` |
| Tensor storage and RAM resources | `memory/`, `src/main/resources/` (repository root) |
| Address generation and traversal | `control/AccessPattern.scala`, `WindowControl.scala`, `WindowTraversal.scala`, `SequentialTraversal.scala`, `PoolControl.scala` |
| Stream and memory interface contracts | `interfaces/Interfaces.scala`, `stream/TensorStream.scala` |
| Model interface and FPGA/UART integration | `top/ModelTop.scala`, `top/FPGATop.scala`, `fpga/` |
| Software reference behavior | `verification/reference/`, `verification/generate_reference.py` (repository root) |

## Current execution constraints

- `ExecutionPlan` requires one input/output, batch size 1, and a single live tensor chain. Branches and skip connections require tensor-lifetime allocation beyond the current two-buffer scheme.
- Each stage contains a memory-backed or sequential operator followed by compatible element-wise operators. `ModelExecutor` shares two activation tensor memories and switches ownership after the stage completes its final write.
- Parallelism must be a positive power of two. P=1 retains the original scheduler and cycles; P=2/4/8 run independent scalar Conv/Linear/MaxPool/sequential chains with shared partitioned banks. `config.mk` still defaults to P=1. P=8 has exact MNIST and focused protocol coverage, but fails routed 100 MHz setup timing; see [P=8 validation](parallel-p8-validation.md). Higher powers remain structural elaboration coverage only.
- Softmax retains one complete scalar chain per stage in banked configurations, reported explicitly during elaboration. It must retain complete normalization groups. Unsupported scalar operator attributes still fail the existing validation rather than silently changing arithmetic.
- P=1 convolution stages share a scalar `WindowControl`. Banked scalar fallbacks use their original traversal with reserved activation responses. Parallel windows use `LaneTraversal`.
- Default activations/weights are signed INT8; biases/accumulators are INT32. Preserve quantization, rounding, shapes, and stream handshake semantics across hardware and software references.

Operators implement computation; scheduling, storage ownership, and traversal belong to their existing modules. When adding an operator, inspect extraction, model parsing, `NodeSemantics`, `NodeBuilder`, and software references for the required integration points. Use existing operator and generator tests as patterns.

`operators.Conv(taps)` and `operators.Linear(inFeatures)` are independently usable
scalar arithmetic cores with external `ScalarParameterResponse` inputs. A matching
weight, and bias for a first operand, must arrive one cycle after input acceptance.
Conv retains its response-hold registers; Linear retains its capture/commit/drain
pipeline and exports its local feature/consume event as `LinearParameterProgress`.
`generator.StoredConv` and `StoredLinear` own the original P=1 parameter ROMs and
global parameter traversal without adding registers or changing enabled addresses.
`NodeBuilder` uses those compatibility adapters. Future scalar lanes must share
external parameter delivery rather than replicate these full-ROM adapters.

Banked Conv lanes instantiate `operators.Conv` directly. `ConvLaneTraversal`
assigns complete windows `lane, lane+P, ...` and preserves input-channel/kernel
tap order. `ConvParameterDelivery` partitions kernels by output channel modulo P,
arbitrates divergent addresses and broadcasts identical reads. ROMs issue only
on scalar input acceptance, retaining the core's one-cycle response and hold
contract. Traversal and global output/parameter identities remain outside scalar
arithmetic. See [parallel Conv](parallel-conv.md) for evidence and limitations.

`generator.LaneWork`, `LaneOutput`, `LaneOutstanding`, and `LaneCompletion` are
elaboration/reference contract descriptions only. They distinguish logical output
identity from physical destination, lane-local final from tensor final, and write
enqueue from commit. Their completion barrier requires every lane's chain and
transactions to drain and every expected output to commit. They do not instantiate
controllers or alter today's P=1 stage scheduling. See
[scalar parameter delivery](scalar-parameter-delivery.md) for verification evidence.

`memory.BankedActivationMemory` provides a separate foundation with P partitioned
banks per activation buffer, reserved and ordered read responses, conflict
arbitration, addressed writes and physical commit accounting. P must be a power
of two; the logical capacity remains unchanged. The P>1 executor uses this fabric;
its variable-latency protocol is separate from `TensorReadPort`. See
[banked activation memory](banked-activation-memory.md) for ownership, reset,
compatibility and verification contracts, and
[parallel scalar execution](parallel-scalar-execution.md) for lane integration,
fallbacks, measured cycles and routed benchmark results.

`Requantize` is a self-contained scalar operator with an elastic input buffer and an arithmetic register stage. It owns requantization arithmetic and aligned tensor metadata directly; any future parallel replication belongs above the scalar operator.

## Ping-pong execution

The following describes the retained P=1 path. Banked execution applies the same
stage plan and whole-buffer ownership, with the separate physical commit barrier
and lane-local final flags described in [parallel scalar execution](parallel-scalar-execution.md).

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

Packed views preserve addresses for all supported consumers. Spaced flat readers, including Linear's repeated feature sweeps, use registered physical addresses with constant increments at block boundaries. Window and grouped readers retain a conservative one-physical-block-per-logical-channel rule. Planning looks through potential element-wise/view tails to the next memory-backed consumer; an incompatible view retains a stored compaction pass. View-only prefixes and final outputs are supported. See [tensor views](tensor-views.md) for rules, validation and measured results.

Only model input and stage outputs contribute to activation storage width. Internal accumulators retain their original widths even when all stored tensors are INT8. Capacity still includes convolution channel spacing. Chaining can therefore reduce storage width, but BRAM savings depend on actual synthesis mapping; it does not change memory banking or parameter storage.

Set `-Dnn2hl.chainOperators=false` to retain one stored stage per operator, or `-Dnn2hl.eliminateViews=false` to keep shape copies with ordinary operator chaining enabled. `ExecutionPlan.build` and `ModelExecutor` also accept explicit arguments for tests. Incompatible capabilities retain a stored boundary. No runtime layout or chain selection is generated. After the final stage, the executor drains the current source memory through the model output interface.

## Supported operators and FPGA interface

The Scala loader accepts Conv, Linear (extracted ONNX Gemm), Flatten, MaxPool, Reshape, Softmax, Tanh, and explicit signed-INT8 Requantize transitions. Conv/Linear metadata expands fused ReLU and requantization into separate execution nodes. Extraction retains changed activation Q/DQ formats as ordered Requantize nodes, including around shape-only operators; identical formats add no stage. These transitions reuse existing traversal, memory ownership and integer arithmetic, with input-zero-point subtraction before scaling when needed. This does not establish asymmetric Conv/Linear support. Extraction also recognizes Add, LeakyRelu, Sigmoid, and standalone Relu, which the Scala loader does not accept as model node types. Extraction success alone does not establish hardware support. In particular, `small_resnet` requires Add and residual branches beyond the current executor. Attribute and shape restrictions are enforced in `ModelLoader`, `ModelInference`, and `NodeBuilder`.

`compile-model` emits `FPGATop` into `generated/fpga/<QUANT_MODEL>/p<PARALLELISM>/`. This top wraps `ModelTop` with a fixed-length UART request/response bridge and exposes `FPGA_CLK`, active-high `RESET`, `UART1_RX`, and `UART1_TX`. Defaults are 100 MHz and 115200 baud. The host sends one complete input tensor as signed INT8 two's-complement bytes in tensor order, then waits for the complete output tensor before sending another request. UART is 8N1; framing errors, overruns, and protocol violations latch a bridge fault requiring reset. Reset is asserted asynchronously and released through two registers. See [FPGA workflow](fpga.md) for clock constraints and board configuration.

`generator/LinearParameterBanks.scala` partitions Linear weights/biases at elaboration and supplies dedicated scalar-lane feeders. `LaneTraversal` repeats complete feature sweeps; the existing dispatcher broadcasts and retains activation responses. See [parallel Linear](parallel-linear.md) for assignments, capacity checks, cycle measurements and routed timing.
