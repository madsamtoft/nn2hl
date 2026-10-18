# Parameter-memory address optimization

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

## Audit and baseline

The baseline is commit `3dd029715697b5303c740108cf0b4cf85b37fe71` and the existing
functional MNIST implementation, using Vivado 2026.1, `xc7a200tfbv484-1`, scalar
execution, a 10 ns clock, and the default physical optimization/timing gate.
Model parameters and reference vectors are reused without retraining.

| Consumer | Original address | Hardware assessment / decision |
| --- | --- | --- |
| Conv weights | `(outputIndex / planeSize) * taps + tapIndex` | Both indices are runtime signals; geometry is constant. Non-power-of-two division/multiplication survives RTL generation and synthesis. Replace with a registered running address. |
| Conv bias | `outputIndex / planeSize` | Shares the expensive quotient. Replace with a channel counter. |
| Linear weights | `outputIndex * inFeatures + inFeature` | FC1's non-power-of-two stride (3136) becomes arithmetic, including a DSP in the baseline. Replace with a running address for non-power-of-two, multi-output configurations. Power-of-two strides reduce to disjoint bit fields; single-output indexing is already just a feature index. Keep those cases. |
| Linear bias | `outputIndex` | Already a register; retain. |
| ParameterMemory Scala/Verilog | `mem[address]` on enabled rising edge | Width/depth calculations and `$readmemh` initialization are static; no address arithmetic. Keep the synchronous read unchanged. |
| Tanh LUT | unsigned activation with sign bit flipped | Scala constructs constants; activation-dependent selection is necessary. No sequential parameter walk to optimize. |
| Softmax exponential LUT | low input-width bits of `activation - max` | Table construction is static; subtraction/selection is intrinsic to the algorithm. Leave unchanged. |

No other operators instantiate `ParameterMemory`. Requantize's scale/shift values
are elaboration parameters, not addressed parameter memories. Activation memories,
PoolControl and SequentialTraversal are outside this change. WindowControl owns
activation coordinates and has its own output-channel state, but does not expose
that state through `TraversalOperatorIO`; its request-side state also precedes the
accepted activation response. Existing `first`, `endGroup`, and `last` flags are
sufficient without coupling the interfaces.

The baseline Conv2 critical path starts at `stage_4/conv/outputIndex_reg[11]` and
ends at `weightMem/data_reg_0_3/ADDRARDADDR[14]`: 12.631 ns, 16 logic levels,
including nine CARRY4s. The baseline FC1 parameter-address path has -2.861 ns slack;
FC2 already has +6.560 ns. This distinguishes real arithmetic costs from harmless
constant expressions and power-of-two indexing.

## Implementation and cycle contract

Conv replaces the flat output index with channel and plane-position counters.
The final-tensor assertion checks their terminal values plus the final tap,
retaining all existing assertions. The tap counter remains for protocol checks.
All geometry calculations remain Scala `Int` calculations during elaboration.

For channel `c` and tap `t`, the running address invariant is `c * taps + t`.
On each accepted input:

* A non-final tap increments the address by one.
* A final tap within a plane subtracts the constant `taps - 1`, returning to the
  same kernel's first weight.
* A final tap at a non-final channel boundary increments by one, reaching the
  next kernel's first weight; the bias channel advances at the same edge.
* The final tensor tap resets the address and channel/position state.

No base register is needed. For MNIST Conv2, the address/channel/position widths
are 15/6/8 bits. The increment and constant rewind feed a selection before the
address register; there is no arithmetic between that register and BRAM.
Channel and position increments have their own narrow carry chains. A base-plus-
tap alternative would retain an adder on the BRAM input or need another address
register. A single variable-increment adder would put the selection before its
carry chain; the chosen constant branches allow parallel evaluation.

Linear's non-power-of-two multi-output case adds a memory-depth-sized address
register. It advances during the existing accumulation cycle for each accepted
input, alongside the feature counter, and resets when consuming the final tensor
operand. This leaves it ready before the next read. Using this existing update
phase also reduces Vivado's replication of the counter across the ROM banks.
Feature and output counters retain their existing checks and bias scheduling.
Read enables, FSM states, lane masks and output handshakes are unchanged.
Although the running address advances before the output is consumed, the FSM
cannot accept another read until that consumption also advances the bias index.

Conv's memory samples the **old** address at the accepting edge; the new address is
available immediately for the next accepted tap. Backpressure never advances
the new state. Conv's operand register, held parameters, saved weight/bias, MAC,
result flags, and shared pipeline enable are unchanged. There is still one
synchronous read cycle and one MAC cycle: without stalls, a result is valid two
clocks after its final accepted tap, with one accepted tap per clock and no
extra inter-group gap. Restarts need no global reset, including a new inference
starting while the previous inference's result is pending.

## Verification

`ParameterAddressSpec` observes actual weight/bias read addresses and enables,
checks bit-exact results and ordering, and checks ready/valid on every clock
against the pre-change pipeline contract. Six Conv geometries and four Linear
geometries cover singletons, non-power-of-two dimensions, multiple channels,
multiple positions, kernels 1/2/3, stride, padding, and three consecutive
inferences per schedule. Each case runs an unstalled schedule followed, without
reset, by a stalled schedule. Boundary-stall coverage is asserted explicitly for
one- and two-tap cases, including the final tensor tap. Longer reductions include
input bubbles within kernels and at boundaries. Every output is held for four
clocks in the stalled schedule, exercising held parameter responses.

The same tests were run on the original production code before applying the
optimization. Deterministic SHA-256 fingerprints cover every valid/ready cycle,
enabled parameter address, and valid output. The existing integration throughput
test separately checks 72 consecutive taps and 18 results four clocks apart.
Its and ConvSerialSpec's missing Verilator annotations were fixed: previously
they silently selected Treadle, which cannot simulate the parameter BlackBox.

| Validation | Result |
| --- | --- |
| `sbt compile` | Passed |
| `sbt -Dsimulator=verilator "testOnly operators.ConvTest operators.LinearTest"` | 20 cases passed (10 inferences per configuration) |
| `sbt -Dsimulator=verilator "testOnly operators.ParameterAddressSpec operators.ConvThroughputSpec operators.ConvSerialSpec"` | 12 cases passed on both original and optimized production code |
| Pre/post trace comparison | All 20 cycle/request/output fingerprints match exactly |
| `make test-model MODEL=mnist PARALLELISM=1` | Passed: one existing vector, 10 bit-exact output transfers, 4,780,339 cycles |
| Final Linear update-phase check: `sbt -Dsimulator=verilator "testOnly operators.LinearTest operators.ParameterAddressSpec"` | 20 cases passed; all 20 trace fingerprints still match the original code |
| `make fpga-synth MODEL=mnist PARALLELISM=1` | Passed |
| `make fpga-build MODEL=mnist PARALLELISM=1` | Routed and produced reports/checkpoint; stopped at the configured negative-setup-slack gate, without a bitstream |

The model test uses the one available reference vector. Restart/backpressure
coverage comes from the deterministic operator tests and repeated operator
reference tests; no additional reference vectors or models were trained.

## Synthesis and routed results

The comparison uses the same tool, part, clock, model, parallelism, constraints,
and implementation settings. Board synthesis uses 2,876 LUTs / 1,757 registers,
versus 2,966 / 1,559 at baseline. Routed results are:

| Metric | Functional baseline | Optimized |
| --- | ---: | ---: |
| WNS | -3.449 ns | -3.355 ns |
| TNS | -3374.714 ns | -2831.122 ns |
| Failing setup endpoints | 2,260 | 1,579 |
| Worst hold slack | +0.128 ns | +0.052 ns |
| Conv2 weight-address data delay | 12.631 ns | 4.590 ns |
| Conv2 weight-address logic levels | 16 (9 CARRY4) | 0 |
| Conv2 weight-address slack | -3.449 ns | +4.880 ns |
| FC1 weight-address slack | -2.861 ns | +1.129 ns |
| Slice LUTs | 3,101 | 2,989 |
| Slice registers | 1,595 | 1,794 |
| CARRY4 primitives | 422 | 389 |
| Unique control sets | 118 | 120 |
| BRAM tiles | 179 | 179 |
| DSP48E1 | 12 | 11 |

Conv2's worst weight-address path now runs directly from
`stage_4/conv/weightAddress_reg[8]` to
`stage_4/conv/weightMem/data_reg_0_6/ADDRARDADDR[8]`. Its remaining 4.590 ns is
register launch and routing, with no intervening logic. Conv1's corresponding
path is 1.338 ns / +7.988 ns slack. FC1's direct address path is 8.390 ns,
also with zero intervening logic levels; substantial routing remains because
its weight ROM spans 104 BRAM primitives. FC2's unchanged address logic has
+7.354 ns slack.

Counter destinations were checked separately so reset distribution does not
obscure the arithmetic/enable result:

| Counter group | Worst data-input slack | Worst enable slack | Worst reset slack |
| --- | ---: | ---: | ---: |
| Conv1 | +3.300 ns | +1.753 ns | +0.294 ns |
| Conv2 | +4.633 ns | +2.540 ns | +1.978 ns |
| FC1 | +1.345 ns | +2.459 ns | -0.758 ns |

Conv2's worst counter data path is 5.383 ns with four logic levels; FC1's
incrementer path is 8.288 ns with three levels. Neither becomes critical.

The register increase is primarily synthesis replication of FC1's address
register: its 19 logical bits occupy 199 physical flip-flops after routing.
Advancing it in Linear's existing accumulation phase limits replication:
advancing on the RAM read enable instead used 2,295 total synthesis registers,
compared with the selected design's 1,757. This is an area/control-distribution
tradeoff, not additional sequential latency. The routed FC1 address bit 0 has
fanout 208, and its reset control net has fanout 200; the latter has -0.758 ns
slack from `modelReset` to a replicated address register's reset pin. Global
`modelReset` fanout is 230 versus 227 at baseline. The reset-distribution issue
is a remaining secondary violation and is not hidden by the address-path gain.

All parameter memories remain: Conv1 has 1 weight + 1 bias BRAM, Conv2 has
8 weight + 1 bias BRAMs, FC1 has 104 weight + 1 bias BRAMs, and FC2 has
1 weight + 1 bias BRAM. These are the same 112 RAMB36 + 6 RAMB18 parameter
primitives as baseline; activation storage contributes another 64 RAMB36s.
All four MAC instances retain 32 accumulator bits and arithmetic primitives.
The removed DSP is the FC1 address multiplier; no MAC or parameter storage was
removed to obtain these results.

## Remaining bottlenecks

The new worst path is PoolControl (`controller_2/kernelY_reg_replica`) to
`handler/memoryA/ram_reg_0_19/ADDRBWRADDR[14]`: -3.355 ns slack, 12.667 ns
data delay, 11 levels including two DSP48E1s and four CARRY4s. It corresponds
to the coordinate/physical-address arithmetic in `PoolControl.scala:24-30`
and the downstream activation-memory selection. The next focused change should
evaluate incremental pooling activation addresses with elaboration-time
rollover corrections, preserving padding, physical channel stride, and the
existing request/advance contract. PoolControl was not modified here.

Other measured setup paths that still fail include FC1 weight-memory response
to MAC accumulation (-3.329 ns, 13.003 ns data delay), Conv1/Conv2 memory-to-MAC
paths (-2.084/-1.733 ns), the Softmax divider (-1.647 ns), and FC2 requantization
(-0.384 ns). FC1 and PoolControl are nearly tied; fixing only pooling is unlikely
to close timing. FC1's ROM output selection and same-cycle MAC mapping should
be examined next, without assuming another pipeline stage is acceptable.

The specific Conv2 arithmetic path is conclusively removed. Whole-design WNS
improves only 0.094 ns, so this is **not** timing closure or evidence of a large
whole-model frequency improvement. TNS improves by 543.592 ns (16.1%) and there
are 681 fewer failing endpoints (30.1%); other paths now set the clock limit.
These measurements cover one baseline and one final implementation, not a
placement-seed sweep. There are no failing hold endpoints or unconstrained
internal endpoints. The existing board reports still flag two input ports and
one output port without I/O-delay constraints; constraints were not changed.

The final standard reports/checkpoint are under
`vivado/build/mnist_int8/p1/xc7a200tfbv484-1/FPGATop/board/`.
Targeted timing, fanout, primitive inventory, and the scripts used to extract
them are under `build/parameter-address-evaluation/`; these generated artifacts
are ignored by Git. The model and final build logs are in that same directory.
