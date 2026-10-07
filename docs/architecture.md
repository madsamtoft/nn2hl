# Hardware Architecture

## Overview

The project generates Chisel hardware from quantized neural-network models.

A trained PyTorch model is exported to ONNX and converted into a hardware-oriented model description. The Scala/Chisel generator loads this description, builds the required operator modules, and connects them into an executable hardware model.

The architecture separates:

- model representation,
- hardware generation,
- execution scheduling,
- tensor storage,
- tensor traversal,
- operator computation,
- streaming interfaces,
- FPGA integration.

Operators are intended to implement computation rather than duplicate model-level scheduling, tensor storage, or traversal logic.

---

## High-Level Data Flow

The generation flow is:

```text
PyTorch model
    |
    v
ONNX
    |
    v
Extracted model description
    |
    v
ModelLoader
    |
    v
QuantizedModel / ModelNode
    |
    v
NodeBuilder
    |
    v
ExecutionPlan / ExecutionStage
    |
    v
ModelExecutor
    |
    +---- TensorMemory
    +---- PipelineControl / Traversal
    +---- Operator modules
    |
    v
ModelTop
    |
    v
FPGATop