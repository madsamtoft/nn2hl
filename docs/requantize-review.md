# Scalar Requantize architecture review

Reviewed at `82507da` using `review-chisel-inference`, targeting the pinned Chisel 3.6.1 toolchain. This iteration changes skill/documentation files only. Proposed hardware equivalence below is derived from source; no candidate hardware has been implemented or formally compared, and no Vivado run was needed.

Validation in this iteration: the skill-creator `quick_validate.py` passed; `sbt "testOnly model.QuantizationTransitionSpec operators.RequantizeTest"` passed all 26 tests (4 transition and 22 operator tests) on the unchanged hardware using the default Treadle backend. The additional integration/model checks below are a strategy for the later implementation, not tests claimed as run here.

## Assessment and provenance

`RequantizeLane` supplies necessary arithmetic and elastic pipeline behavior, but its separate module boundary is unnecessary for current callers. It has exactly one source instantiation, inside scalar `Requantize`; there is no remaining lane array, cross-lane reduction, parameter distributor or lane scheduler to preserve.

History establishes the origin: before `9ecfa8c`, `Requantize(parallelism, ...)` instantiated `Seq.fill(parallelism)` children, reduced their ready/valid signals and aligned per-lane metadata. `9ecfa8c` ("Moved Parallelism away from operators") removed that internal parallelism and retained one child. `9278882` subsequently added the parent's elastic input buffer. `040a5bd` added input-zero-point centering for explicit quantization transitions. Thus the lane boundary is a leftover of internal parallelism; the arithmetic, buffering and metadata behavior are current requirements. The old multi-lane control was already removed, so deleting the class now does not remove such hardware.

## Current hierarchy and ownership

`ModelExecutor` → `ExecutionStage` → `NodeBuilder.buildStreamNode` → `buildRequantize` → `Requantize` → `RequantizeLane`.

- [NodeBuilder](../src/main/scala/generator/NodeBuilder.scala) supplies input/output widths, scale, output zero point, precision and input zero point. `connectScalarOperator` requires one lane. [ExecutionStage](../src/main/scala/generator/ExecutionStage.scala) supplies active-stage reset and completion on the final output transfer; memory ownership and scheduling remain outside the operator.
- [Requantize](../src/main/scala/operators/Requantize.scala) exposes `TensorStreamIO(1, ...)`: signed scalar payload inside one-element Vecs, `laneValid`, `last`, valid and ready. Static index 0 introduces no dynamic lane-selection mux. It owns input buffering, metadata buffering and parent ready logic.
- [RequantizeLane](../src/main/scala/operators/common/RequantizeLane.scala) exposes two scalar `StreamPort[SInt]` ports. It owns fixed-point constant construction, optional input centering, multiplication, rounding decisions, the arithmetic pipeline stage, output-zero-point addition, saturation and that stage's ready/valid logic. It has no tensor metadata, memory, BlackBox, parameter RAM or runtime configuration interface.
- [Interfaces](../src/main/scala/interfaces/Interfaces.scala) require stable valid payload until transfer. `laneValid` describes tensor payload lanes; it does not gate this operator's arithmetic or stream valid. Keep the one-element tensor interface even after removing the internal lane class.

## Arithmetic and parameters to preserve

At elaboration, `m = BigInt(Math.round(scale * (1L << F)))` and `M = m.bitLength + 1` construct a positive signed multiplier literal. Runtime arithmetic computes `(x - inputZeroPoint) * m`, rounds the fixed-point product to nearest with ties to even, adds the output zero point and clamps to signed output bounds.

The centering subtraction is elaborated only when the input zero point is nonzero and uses expanding `-&`; this is necessary to avoid INT8 subtraction overflow. The product width is the sum of centered-input and signed-multiplier widths. Sign padding to at least `F + 1` bits ensures guard/sticky slices exist. An arithmetic right shift by the constant `F` produces the integer part; guard/sticky and integer parity decide rounding for positive and negative inputs. Only that integer part and one round-up bit are registered, rather than the full product. Two expanding `+&` operations apply rounding and output offset before [clampSigned](../src/main/scala/operators/common/QuantizedMath.scala) compares against signed bounds and narrows the result. These are source operators, not measured DSP/LUT counts; constant arithmetic can simplify during synthesis.

Constructor requirements are positive input/output widths and scale, `F >= 2`, and `m > 0`. Preserve the signature, defaults (F=32, input zero point 0), requirements, literal construction and widths. The operator supports configurable signed widths, including accumulator-to-INT8 and widened outputs; explicit Q/DQ nodes accepted by `ModelLoader` are restricted to signed INT8. Input/output zero points and scale are per-instance constants, not per-channel or per-beat inputs.

Existing limitations are outside this cleanup: `1L << F` uses JVM Long shift semantics and `Math.round` returns Long, so a lower-bound-only precision check does not establish arbitrary large-F support. Scala constant rounding also differs from NumPy ties-to-even at exact multiplier half ties, as already recorded in [verification](verification.md). Preserve these behaviors rather than silently changing arithmetic during a hierarchy cleanup.

## State and cycle contract

Let `I` be the input width and `J = max(C + M, F + 1) - F`, where `C` is the centered expression's width (I with zero input offset; otherwise `max(I, signedLiteralWidth(inputZeroPoint)) + 1`). J is the integer-part register width under the pinned width rules. See the official [width-inference reference](https://www.chisel-lang.org/docs/explanations/width-inference) and [3.6.1 API](https://javadoc.io/doc/edu.berkeley.cs/chisel3_2.13/3.6.1/index.html).

| Owner | Registers | Reset and enable |
| --- | --- | --- |
| Parent input stage | `inputDataReg` (I), `inputValidReg`, `inputLaneValidReg`, `inputLastReg` | Three Bools reset false; valid updates on inputReady; data/metadata capture only on accepted valid input |
| Child arithmetic stage | `integerReg` (J), `roundUpReg`, `validReg` | Only valid resets false; valid updates on arithmeticReady; integer/round-up capture only with buffered valid input |
| Parent arithmetic-stage metadata | `outputLaneValidReg`, `outputLastReg` | Both reset false; advance on arithmeticReady, even when buffered valid is false |

Total: nine source register declarations, `I + J + 7` state bits before optimization. Seven Bools include five reset metadata/valid bits in the parent, one reset valid bit in the child, and one unreset round-up bit. There is no registered saturated output; rounding addition, offset and clamp are combinational after the integer register. Invalid-cycle payloads need not represent a beat, but preserve the existing enables and reset behavior for a direct move.

With `v0 = inputValidReg`, `v1 = child.validReg`, and downstream ready `r`:

```text
arithmeticReady = !v1 || r
inputReady      = !v0 || arithmeticReady
out.valid       = v1
if arithmeticReady: v1_next = v0
if inputReady:      v0_next = in.valid
```

Arithmetic and output metadata advance together under arithmeticReady, using the old input-stage values on the clock edge. Input data/metadata advance independently under inputReady and in.valid. These rules permit simultaneous drain, advance and refill, and filling the empty input slot while the occupied arithmetic slot stalls. When both slots are full and r is false, both hold; the combinational output remains stable because its registered operands and metadata hold.

For an empty pipeline with no stalls, a beat accepted at edge E0 enters the arithmetic registers at E1; its output becomes valid after E1 and can transfer at E2. This is two register stages and two edge intervals from input transfer to earliest output transfer. Steady-state initiation interval is one cycle; capacity is two beats. Backpressure extends latency. Preserve both stages, including the input register introduced to separate the memory response from multiplication, and the combinational ready path.

## Minimal proposed cleanup (not implemented)

1. Modify only `src/main/scala/operators/Requantize.scala` for production behavior: replace the child import with `QuantizedMath.clampSigned`, move its validation/constants/arithmetic and three registers into the parent, and feed centering from `inputDataReg`. Keep the public constructor and `TensorStreamIO(1, ...)` unchanged.
2. Introduce a local `arithmeticReady = !validReg || io.out.ready`; replace `lane.io.in.ready` uses with it. Update arithmetic valid from `inputValidReg`, and arithmetic payload only when that valid is set. Preserve parent input enables, arithmetic-stage metadata enables and resets exactly. Connect output data directly to the moved clamp expression and output valid to the moved valid register. Remove child wiring and update comments to name pipeline stages. Do not substitute `roundFixedSigned` across the register boundary: its combinational placement differs from the split integer/round-up pipeline.
3. Delete `src/main/scala/operators/common/RequantizeLane.scala` after confirming no new callers. Retain `QuantizedMath`, stream interfaces, one-element `laneValid` metadata, `NodeBuilder`, precision configuration, loader, references, extraction and execution/memory modules unchanged.
4. Extend `src/test/scala/operators/RequantizeTest.scala` with the focused protocol checks below. Existing transition/integration suites need no hierarchy adaptation. No generic lane controller, P constructor parameter, memory change or scheduling change is required.

| Aspect | Current | Proposed direct implementation |
| --- | --- | --- |
| Source module instances per scalar operation | Requantize plus one RequantizeLane | One Requantize |
| State and stages | I+J+7 bits, two elastic stages | Same state/types/enables/resets and stages |
| Runtime arithmetic | Optional centering subtract, one constant multiply, guard/sticky/parity logic, two expanding additions, clamp comparisons/muxes | Same expressions and placement |
| Timing and capacity | E0 input / E1 arithmetic / earliest E2 transfer; II=1; capacity=2 | Same ready/valid equations and metadata alignment |
| Quantization | Per-instance constants; configurable signed widths and F; input/output offsets; ties-to-even product rounding; saturation | Same accepted parameters and existing limitations |
| Parameter/control distribution | Constructor forwarding to child; two local ready/valid stages | Constants and both stages owned directly by parent |
| Future replication | Can already instantiate independent scalar Requantize modules | Same option, without a child class |

Independent scalar modules can each own both stages and their quantization constants for future P>1 use. Placement belongs above the scalar operator, potentially at the generator boundary; a future packed stream would still need correctly designed splitting/joining, partial-beat metadata and backpressure coordination. Independent instantiation does not establish model-level P>1 support: the current executor and scalar NodeBuilder connection reject it. No such support is part of this plan.

## Dependencies and validation

Repository searches found no direct child users or tests poking `dut.lane`, and no RequantizeLane-specific hierarchical constraints in `vivado/scripts`. Tests exercise Requantize's public interface or model execution. Emitted child hierarchy and internal waveform names will change; external scripts not tracked here cannot be assessed. No public operator port or constructor needs to change.

Required regression checks for the later hardware cleanup:

- Run `sbt "testOnly operators.RequantizeTest model.QuantizationTransitionSpec"` before and after. Existing coverage includes signed input extremes, configurable widths/scales, rounding, saturation, nonzero output offsets, exhaustive INT8 values, stalled output/metadata, nonzero input centering, ordered transitions around shape operators and executor restart. The random Requantize configurations are unseeded; save/reuse vectors or fix the seed for an actual baseline/candidate comparison.
- Add deterministic cycle checks for the two-stage/E0–E2 contract, II=1, filling both slots under sustained backpressure, simultaneous drain/refill, input bubbles, single-beat `last`, and stability of data/valid/last/laneValid throughout stalls. Reset with both slots occupied must cancel pending beats and allow a clean new transfer. Legal scalar tensor beats have laneValid(0)=true; do not introduce empty-lane semantics.
- Add compact directed arithmetic cases at nondefault precision (including F=2), positive/negative exact ties and adjacent values, both saturation limits, and nonzero input/output offsets together. Keep an independent integer oracle. The transition suite currently tests nonzero input offset with unity scale; include a fractional scale with centering and widening in the deterministic additions.
- Run `sbt "testOnly generator.SequentialExecutionSpec generator.StoredConvSpec model.MemoryHandlerOperatorsSpec"` for P=1 shape/widening, stored accumulator requantization, shared-memory integration and restart. The last suite's package is `model` despite its source directory. StoredConvSpec requires the existing tiny_conv fixture; do not train to run it.
- Finally use existing matching integer-reference artifacts with `make test-nodes MODEL=<affected-model> PARALLELISM=1` and `make test-model MODEL=<affected-model> PARALLELISM=1`. Preserve vectors, precision and provenance; no extraction change or retraining is needed. If references are missing, prepare them with `reference-only` as documented in testing.md.

For the proposed implementation, inspect emitted RTL only as needed to confirm state widths, arithmetic placement and removal of the wrapper hierarchy; do not edit generated files. Cycle comparison should check ready/valid every cycle and payload/metadata when valid, including stalls, rather than relying only on final numeric outputs. Passing current-design tests is a baseline, not proof of the unimplemented candidate.

No register, operator, LUT/FF/BRAM/DSP or timing reduction is claimed. Source hierarchy is simpler; FPGA effects remain unmeasured and may be unchanged after synthesis flattening. A later performance claim requires equivalent synthesis/routed evidence under matching settings.
