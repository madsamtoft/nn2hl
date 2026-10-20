# MNIST numerical validation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical observations extracted from the former verification guide.
> Results belong to the artifacts, seeds and tool versions below.

### MNIST investigation and remaining approximations

The confirmed extraction defect was an omitted post-Flatten conversion: MaxPool/Flatten stores scale `0.05425221845507622`, while Linear consumes `0.05350131541490555`. Previously the format was relabeled without changing bytes. Extraction now emits `/activation_post_process_5/QuantizeLinear` as an explicit Requantize stage and connects Linear to its result. The existing two-buffer scheduling and integer-only execution are unchanged. The original ONNX and parameter HEX files were checked byte-for-byte against the pre-fix artifacts; only MNIST's extracted description and references were regenerated.

Distinct effects were isolated using the existing MNIST artifacts, CPU ONNX Runtime 1.29.0, precision 32/24, and deterministic inputs:

| Cause | Evidence |
| --- | --- |
| Missing operation (fixed) | Seed 42 previously gave four final differences, maximum nine, with the default optimized runtime. Retaining the post-Flatten conversion removes this semantic omission. |
| Runtime-kernel approximation (oracle policy fixed) | With the conversion present, optimized ORT produced 105 instead of 106 at output index 4. Freezing its optimized graph and exposing boundaries located the difference in `QLinearSoftmax`; an isolated DQ/Softmax/Q graph reproduced it with identical logits. That kernel floors reciprocal output scale to 127. Original operators retain approximately 127.500386. The semantic oracle now uses the unfused original operators, not this substituted approximation. See [ORT's kernel implementation](https://github.com/microsoft/onnxruntime/blob/main/onnxruntime/contrib_ops/cpu/quantization/qlinear_softmax.cc). |
| INT32 bias approximation (retained) | With original operators and seed 42, the first numerical divergence is five one-unit Conv1 quantized values. Replacing only ONNX's floating Conv1 bias with its existing rounded INT32-bias representation removes those differences. Fixed-point requantization versus ideal float64 arithmetic on the integer accumulators gives no differences there; accumulator magnitude is at most 58,338, so overflow is excluded. Subsequent intermediate differences can propagate even when final output agrees. |
| Hardware Softmax approximation (retained) | With seed 0, the logits entering Softmax match ONNX exactly, but two final values differ by one: integer `[0,6,1,0,75,45,1,0,0,0]`, ONNX `[0,6,0,0,74,45,1,0,0,0]`. Using the existing rounded reciprocal 128 instead of 127.500386 reproduces both differences independently, without changing exponential precision. This approximation is shared by hardware and integer references. |

For seeds 1, 42 and 43, corrected integer final outputs exactly match the original unfused ONNX graph. Seed 0 retains the two explained Softmax differences; no tolerance was introduced. Complete Verilator model tests for seed 42 passed against both sources, and all 16 integer-node cases passed. Both complete-model runs measured 4,783,479 cycles. The extra stage is a correctness cost, not a timing optimization. Additional seeds were Python differential checks, not hardware simulations. These sampled results are not a claim of universal bit-exact ONNX equivalence.

Use identical source artifacts, runtime policy and input hashes when reproducing these observations. Exposing intermediate outputs before runtime optimization can change fusions; compare original operators directly or freeze the optimized graph before instrumenting it. Fixing the retained bias or Softmax approximations would require separately justified arithmetic work, not a tolerance or a change made solely to match final outputs.

