# Scalar Requantize architecture review

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Originally reviewed at `82507da` using `review-chisel-inference`, targeting the pinned Chisel 3.6.1 toolchain. The cleanup has now been implemented against baseline `57c138f`: Requantize owns the complete scalar implementation and RequantizeLane.scala has been removed. Both elastic stages, arithmetic expressions, widths, enables, resets and public interfaces are retained. No Vivado run or formal equivalence check was performed.

The original review passed skill validation and 26 focused Treadle tests on unchanged hardware. For implementation, five deterministic tests were added and all 31 focused tests passed on both baseline and candidate. Operator tests used Verilator 5.044; the four transition tests use Treadle because their annotations do not request the Verilator backend. See the implementation validation record below for integration, RTL and model results.

## Assessment and provenance

At review time, `RequantizeLane` supplied necessary arithmetic and elastic pipeline behavior, but its separate module boundary was unnecessary for callers. It had exactly one source instantiation, inside scalar `Requantize`; there was no remaining lane array, cross-lane reduction, parameter distributor or lane scheduler to preserve. The cleanup moves its necessary behavior into Requantize.

History establishes the origin: before `9ecfa8c`, `Requantize(parallelism, ...)` instantiated `Seq.fill(parallelism)` children, reduced their ready/valid signals and aligned per-lane metadata. `9ecfa8c` ("Moved Parallelism away from operators") removed that internal parallelism and retained one child. `9278882` subsequently added the parent's elastic input buffer. `040a5bd` added input-zero-point centering for explicit quantization transitions. Thus the lane boundary is a leftover of internal parallelism; the arithmetic, buffering and metadata behavior are current requirements. The old multi-lane control was already removed, so deleting the class now does not remove such hardware.

## Baseline hierarchy and ownership

`ModelExecutor` → `ExecutionStage` → `NodeBuilder.buildStreamNode` → `buildRequantize` → `Requantize` → `RequantizeLane`.

- [NodeBuilder](../../src/main/scala/generator/NodeBuilder.scala) supplies input/output widths, scale, output zero point, precision and input zero point. `connectScalarOperator` requires one lane. [ExecutionStage](../../src/main/scala/generator/ExecutionStage.scala) supplies active-stage reset and completion on the final output transfer; memory ownership and scheduling remain outside the operator.
- [Requantize](../../src/main/scala/operators/Requantize.scala) exposes `TensorStreamIO(1, ...)`: signed scalar payload inside one-element Vecs, `laneValid`, `last`, valid and ready. Static index 0 introduces no dynamic lane-selection mux. It owns input buffering, metadata buffering and parent ready logic.
- The former `operators/common/RequantizeLane.scala` exposed two scalar `StreamPort[SInt]` ports. It owned fixed-point constant construction, optional input centering, multiplication, rounding decisions, the arithmetic pipeline stage, output-zero-point addition, saturation and that stage's ready/valid logic. It had no tensor metadata, memory, BlackBox, parameter RAM or runtime configuration interface. These responsibilities now live directly in Requantize, with no child ports.
- [Interfaces](../../src/main/scala/interfaces/Interfaces.scala) require stable valid payload until transfer. `laneValid` describes tensor payload lanes; it does not gate this operator's arithmetic or stream valid. Keep the one-element tensor interface even after removing the internal lane class.

The completed hierarchy ends at Requantize: `ModelExecutor` → `ExecutionStage` → `NodeBuilder.buildStreamNode` → `buildRequantize` → `Requantize`. NodeBuilder, stage reset/completion, memory ownership and scheduling are unchanged.

## Arithmetic and parameters to preserve

At elaboration, `m = BigInt(Math.round(scale * (1L << F)))` and `M = m.bitLength + 1` construct a positive signed multiplier literal. Runtime arithmetic computes `(x - inputZeroPoint) * m`, rounds the fixed-point product to nearest with ties to even, adds the output zero point and clamps to signed output bounds.

The centering subtraction is elaborated only when the input zero point is nonzero and uses expanding `-&`; this is necessary to avoid INT8 subtraction overflow. The product width is the sum of centered-input and signed-multiplier widths. Sign padding to at least `F + 1` bits ensures guard/sticky slices exist. An arithmetic right shift by the constant `F` produces the integer part; guard/sticky and integer parity decide rounding for positive and negative inputs. Only that integer part and one round-up bit are registered, rather than the full product. Two expanding `+&` operations apply rounding and output offset before [clampSigned](../../src/main/scala/operators/common/QuantizedMath.scala) compares against signed bounds and narrows the result. These are source operators, not measured DSP/LUT counts; constant arithmetic can simplify during synthesis.

Constructor requirements are positive input/output widths and scale, `F >= 2`, and `m > 0`. Preserve the signature, defaults (F=32, input zero point 0), requirements, literal construction and widths. The operator supports configurable signed widths, including accumulator-to-INT8 and widened outputs; explicit Q/DQ nodes accepted by `ModelLoader` are restricted to signed INT8. Input/output zero points and scale are per-instance constants, not per-channel or per-packet inputs.

Existing limitations are outside this cleanup: `1L << F` uses JVM Long shift semantics and `Math.round` returns Long, so a lower-bound-only precision check does not establish arbitrary large-F support. Scala constant rounding also differs from NumPy ties-to-even at exact multiplier half ties, as already recorded in [verification](../testing.md). Preserve these behaviors rather than silently changing arithmetic during a hierarchy cleanup.

## State and cycle contract

Let `I` be the input width and `J = max(C + M, F + 1) - F`, where `C` is the centered expression's width (I with zero input offset; otherwise `max(I, signedLiteralWidth(inputZeroPoint)) + 1`). J is the integer-part register width under the pinned width rules. See the official [width-inference reference](https://www.chisel-lang.org/docs/explanations/width-inference) and [3.6.1 API](https://javadoc.io/doc/edu.berkeley.cs/chisel3_2.13/3.6.1/index.html).

All registers below now belong directly to Requantize; the ownership column records their baseline location.

| Baseline owner | Registers | Reset and enable |
| --- | --- | --- |
| Parent input stage | `inputDataReg` (I), `inputValidReg`, `inputLaneValidReg`, `inputLastReg` | Three Bools reset false; valid updates on inputReady; data/metadata capture only on accepted valid input |
| Child arithmetic stage | `integerReg` (J), `roundUpReg`, `validReg` | Only valid resets false; valid updates on arithmeticReady; integer/round-up capture only with buffered valid input |
| Parent arithmetic-stage metadata | `outputLaneValidReg`, `outputLastReg` | Both reset false; advance on arithmeticReady, even when buffered valid is false |

Total: nine source register declarations, `I + J + 7` state bits before optimization. Seven Bools include five reset metadata/valid bits in the parent, one reset valid bit in the child, and one unreset round-up bit. There is no registered saturated output; rounding addition, offset and clamp are combinational after the integer register. Invalid-cycle payloads need not represent a packet, but preserve the existing enables and reset behavior for a direct move.

With `v0 = inputValidReg`, `v1 = validReg` (formerly child.validReg), and downstream ready `r`:

```text
arithmeticReady = !v1 || r
inputReady      = !v0 || arithmeticReady
out.valid       = v1
if arithmeticReady: v1_next = v0
if inputReady:      v0_next = in.valid
```

Arithmetic and output metadata advance together under arithmeticReady, using the old input-stage values on the clock edge. Input data/metadata advance independently under inputReady and in.valid. These rules permit simultaneous drain, advance and refill, and filling the empty input slot while the occupied arithmetic slot stalls. When both slots are full and r is false, both hold; the combinational output remains stable because its registered operands and metadata hold.

For an empty pipeline with no stalls, a packet accepted at edge E0 enters the arithmetic registers at E1; its output becomes valid after E1 and can transfer at E2. This is two register stages and two edge intervals from input transfer to earliest output transfer. Steady-state initiation interval is one cycle; capacity is two packets. Backpressure extends latency. Preserve both stages, including the input register introduced to separate the memory response from multiplication, and the combinational ready path.

## Completed cleanup

1. Modified only `src/main/scala/operators/Requantize.scala` for production behavior: replaced the child import with `QuantizedMath.clampSigned`, moved its validation/constants/arithmetic and three registers into the parent, and fed centering from `inputDataReg`. The public constructor and `TensorStreamIO(1, ...)` are unchanged.
2. Added local `arithmeticReady = !validReg || io.out.ready` in place of child ready wiring. Arithmetic valid still updates from `inputValidReg`, and arithmetic payload only when that valid is set. Parent input enables, arithmetic-stage metadata enables and resets are unchanged. Output data connects directly to the moved clamp expression, and output valid to the moved valid register. No substitution of `roundFixedSigned` across the register boundary was made.
3. Deleted `src/main/scala/operators/common/RequantizeLane.scala` after confirming no other callers. `QuantizedMath`, stream interfaces, one-element `laneValid` metadata, `NodeBuilder`, precision configuration, loader, references, extraction and execution/memory modules are unchanged.
4. Extended `src/test/scala/operators/RequantizeTest.scala` with the focused checks below. No tests needed hierarchy adaptation. `MemoryHandlerOperatorsSpec` now explicitly requests Verilator when selected, so its ParameterMemory BlackBox can be simulated. No generic lane controller, P constructor parameter, memory change or scheduling change was introduced.

| Aspect | Baseline | Completed direct implementation |
| --- | --- | --- |
| Source module instances per scalar operation | Requantize plus one RequantizeLane | One Requantize |
| State and stages | I+J+7 bits, two elastic stages | Same state/types/enables/resets and stages |
| Runtime arithmetic | Optional centering subtract, one constant multiply, guard/sticky/parity logic, two expanding additions, clamp comparisons/muxes | Same expressions and placement |
| Timing and capacity | E0 input / E1 arithmetic / earliest E2 transfer; II=1; capacity=2 | Same ready/valid equations and metadata alignment |
| Quantization | Per-instance constants; configurable signed widths and F; input/output offsets; ties-to-even product rounding; saturation | Same accepted parameters and existing limitations |
| Parameter/control distribution | Constructor forwarding to child; two local ready/valid stages | Constants and both stages owned directly by parent |
| Future replication | Can already instantiate independent scalar Requantize modules | Same option, without a child class |

Independent scalar modules can each own both stages and their quantization constants for future P>1 use. Placement belongs above the scalar operator, potentially at the generator boundary; a future packed stream would still need correctly designed splitting/joining, partial-packet metadata and backpressure coordination. Independent instantiation does not establish model-level P>1 support: the current executor and scalar NodeBuilder connection reject it. No such support is part of this plan.

## Dependencies and validation

Repository searches found no direct child users or tests poking `dut.lane`, and no RequantizeLane-specific hierarchical constraints in `vivado/scripts`. Tests exercise Requantize's public interface or model execution. Emitted child hierarchy and internal waveform names will change; external scripts not tracked here cannot be assessed. No public operator port or constructor needs to change.

Regression coverage:

- Ran `sbt -Dsimulator=verilator "testOnly operators.RequantizeTest model.QuantizationTransitionSpec"` before and after. Existing coverage includes signed input extremes, configurable widths/scales, rounding, saturation, nonzero output offsets, exhaustive INT8 values, stalled output/metadata, nonzero input centering, ordered transitions around shape operators and executor restart. The current RandomTestUtils is seeded with 42; the original review's statement that it was unseeded no longer applies. Both focused invocations used the same suite selection/order, and emitted scalar configurations matched.
- Added deterministic cycle checks for the two-stage/E0–E2 contract, II=1, filling both slots under sustained backpressure, simultaneous drain/refill, input bubbles, single-packet and consecutive-tensor `last`, and stability of data/valid/last/laneValid throughout stalls. Reset with both slots occupied cancels pending packets and allows a clean first transfer. Legal scalar tensor packets have laneValid(0)=true; no empty-lane semantics were introduced.
- Added four exhaustive INT8 sweeps with independent rational integer oracles: F=2 scales 1/4, 3/2 and 5/4, plus F=8 scale 3/8. They cover signed exact ties/adjacent values, saturation, nonzero input/output offsets together, widened centering and a 16-bit output, with periodic stalls and repeated tensor boundaries. Parameters remain constructor constants; transaction-level reconfiguration is unsupported. The transition executor test covers different constants in consecutive stages and restart.
- Integration selection is `sbt -Dsimulator=verilator -Dnn2hl.verify=true "testOnly model.SequentialExecutionSpec model.MemoryHandlerOperatorsSpec"`. Both suites are in package `model` despite their source directory. StoredConvSpec could not be selected meaningfully because its required `src/test/resources/models/tiny_conv_int8/model.json` fixture is absent; no training or synthetic replacement was performed. Full MNIST node/model checks cover stored Conv results and downstream requantization.
- Ran `make test-nodes MODEL=mnist PARALLELISM=1 TEST_VECTORS=1 REFERENCE_SOURCE=integer SIMULATOR=verilator` and `make test-model` with the same configuration for both `REFERENCE_SOURCE=integer` and `onnx`. The complete-model commands were run on both baseline and candidate; node checks were run on the candidate. References were regenerated only to match the current artifacts and seed, as recorded below.

Emitted RTL comparison checks state widths, arithmetic placement and removal of the child hierarchy; generated files were not edited. The new protocol test checks ready/valid every cycle and payload/metadata whenever valid, including stalls, rather than relying only on final numeric outputs. These are simulation and structural checks, not a formal proof for every parameter/input combination.

## Implementation validation record

Baseline and candidate use the same current model artifacts, numerical precision 32/24, P=1 and one synthetic input vector generated with seed 42. Both sources were regenerated with `make reference-only MODEL=mnist REFERENCE_SOURCE=<integer|onnx> REFERENCE_SEED=42`, without training or extraction changes. The old integer manifest had an unspecified seed; the old ONNX manifest used seed 42 but identified different model/parameter files. Original reference directories, baseline RTL, and before/after logs were preserved in `/private/tmp/requantize-review-444bvoxx`.

Reproduction identities (SHA-256):

- Current `artifacts/mnist_int8/model.json`: `e246dd2afa9ac8790ccb0545b353b6aed9d3298c689f67beb489da892147db31`.
- Current `artifacts/mnist_int8.onnx`: `3b8448e6ec1746d72d04581cdd72b81db76c6fc5975ffdfc19084cb4d755b318`.
- Shared `input_000.hex`: `68fea41f98edd4019771d50fcd917fbb3acfced23bbca5f90db6d04fe7bacfb6`.
- Integer `reference.json`: `ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7`.
- ONNX `reference.json`: `f2f48b065a919c6cf36c59ef7d21af459d5cd4c4264d6a4f8fe38d1eefffe012`.

The manifests retain parameter hashes, precision, NumPy/ONNX Runtime versions and `ORT_DISABLE_ALL` oracle policy. These artifacts differ from those used for the historical ONNX success in verification.md, so that result cannot be reused as a current-model pass.

| Check | Baseline | Inlined implementation |
| --- | --- | --- |
| Focused operator/transition tests | 31 passed | Same 31 passed |
| Shape/widening/restart and shared-handler integration | Not repeated in this iteration | All 3 tests passed after correcting the backend annotation |
| MNIST integer node tests | Not repeated in this iteration | All 16 passed |
| MNIST integer model, seed 42 | Exact pass; 4,783,479 cycles | Exact pass; 4,783,479 cycles |
| MNIST ONNX model, seed 42 | Fails at output index 3: 86 versus 85 | Identical failure at the same output |

Cycles use ModelTopTest's setup + input transfer + compute/output boundary at P=1, excluding compilation and UART. ONNX checks abort at packet 3, so they do not report a complete-model cycle count. Candidate requantization-node cycle counts were 25,091 (Conv1), 12,547 (Conv2), 3,139 (explicit post-Flatten transition), 131 (Linear1) and 13 (Linear2). Those are measured node-interface cycles, not whole-model stage execution measurements or P>1 projections.

The first integration attempt used the review's incorrect `generator.SequentialExecutionSpec` name and selected only MemoryHandlerOperatorsSpec. Its linear-only case failed under Treadle before any Requantize operation because ParameterMemory was an unimplemented external module. Adding an explicit VerilatorBackendAnnotation and using the actual `model.SequentialExecutionSpec` package made the intended three tests pass. The helper's simulator property alone does not add the backend annotation. StoredConvSpec remains unrun because its fixture is absent, as noted above; no failure was hidden by a zero-test command.

Scalar emitted RTL was compared for all 27 operator configurations before and after: nine non-initialization register declarations with identical names/widths, identical binary arithmetic/compare counts, and no remaining RequantizeLane module. Recursively expanding named wire expressions and substituting the old scalar input port with `inputDataReg` also produced exact matches for product, integer-part, guard/sticky, rounding and output-offset expressions in every configuration. The centered F=2 protocol configuration retains 26 state bits (8-bit input, 11-bit integer part, seven Bools); the fixed 32-bit-input test 0 retains 64 (32+25+7). The constant multiply remains before the integer/round-up registers; rounding increment, output offset and clamp remain after them. Full MNIST RTL likewise contains no RequantizeLane definition. These are structural observations on emitted RTL, excluding simulator-only `_RAND_*` initialization variables, not synthesized resource measurements.

### Existing ONNX discrepancy on current artifacts

Using `debug-reference-mismatch`, the seed-42 final discrepancy was reproduced on the original hierarchy before inlining. Quantized logits entering Softmax match the original unfused ONNX graph exactly:

```text
[-25, -17, -14, -6, -28, -9, -20, -27, -10, -20]
integer output: [0, 1, 3, 86, 0, 23, 0, 0, 15, 0]
ONNX output:    [0, 1, 3, 85, 0, 23, 0, 0, 15, 0]
```

The existing rounded reciprocal output scale (128 rather than approximately 127.500386) independently reproduces the one-unit difference at index 3 using the same logits. Thus the final discrepancy is introduced by the retained Softmax approximation, not by Requantize's lane boundary. Both original and inlined hardware are checked against these exact expectations; no tolerance, reference substitution or arithmetic adjustment is introduced. This cleanup does not establish universal ONNX equivalence.

No register, operator, LUT/FF/BRAM/DSP or timing reduction is claimed. Source hierarchy is simpler; FPGA effects remain unmeasured and may be unchanged after synthesis flattening. A later performance claim requires equivalent synthesis/routed evidence under matching settings.
