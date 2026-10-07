# Hardware architecture

## Flow and source boundaries

PyTorch → quantized ONNX → extracted `artifacts/<quantized-name>/model.json` and parameters → Scala model loading → execution planning → Chisel modules → FPGA RTL.

Paths below are relative to `src/main/scala/` unless stated otherwise.

| Responsibility | Source entry points |
| --- | --- |
| Train, quantize, export, extract | `training/{train,quantization,export,extract}.py` (repository root) |
| Parse model data, infer shapes, resolve parameters | `model/ModelLoader.scala`, `ModelInference.scala`, `ModelNode.scala`, `QuantizedModel.scala` |
| Derive tensor layouts, access patterns, stages, storage capacity | `generator/ExecutionPlan.scala`, `NodeSemantics.scala` |
| Schedule stages and own shared tensor lifetimes | `generator/ModelExecutor.scala` |
| Connect one operation to traversal and output streams | `generator/ExecutionStage.scala`, `MemoryConnections.scala`, `HardwareTensor.scala` |
| Instantiate supported operators and validate their attributes | `generator/NodeBuilder.scala` |
| Computation and fixed-point arithmetic | `operators/`, `operators/common/`, `config/HardwareConfig.scala` |
| Tensor storage and RAM resources | `memory/`, `src/main/resources/` (repository root) |
| Address generation and traversal | `control/AccessPattern.scala`, `WindowControl.scala`, `WindowTraversal.scala`, `SequentialTraversal.scala`, `PoolControl.scala` |
| Stream and memory interface contracts | `interfaces/Interfaces.scala`, `stream/TensorStream.scala` |
| Model interface and FPGA/UART integration | `top/ModelTop.scala`, `top/FPGATop.scala`, `fpga/` |
| Software reference behavior | `verification/reference/`, `verification/generate_reference.py` (repository root) |

## Current execution constraints

- `ExecutionPlan` requires one input/output, batch size 1, and a single live tensor chain. Branches and skip connections require tensor-lifetime allocation beyond the current two-buffer scheme.
- Each stage contains one operation. `ModelExecutor` shares two activation tensor memories and switches ownership after the operation completes its writes.
- Model execution currently requires `parallelism == 1`. `config.mk` defaults to 4; explicitly pass `PARALLELISM=1` for model generation and verification.
- Convolution stages share a scalar `WindowControl` configured by the executor. Other access patterns are connected through `MemoryConnections`.
- Default activations/weights are signed INT8; biases/accumulators are INT32. Preserve quantization, rounding, shapes, and stream handshake semantics across hardware and software references.

Operators implement computation; scheduling, storage ownership, and traversal belong to their existing modules. When adding an operator, inspect extraction, model parsing, `NodeSemantics`, `NodeBuilder`, and software references for the required integration points. Use existing operator and generator tests as patterns.
