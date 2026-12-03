# Flatten and Reshape storage views

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Compatible Flatten/Reshape nodes now change logical shape without a separate
activation-memory pass. The executor retains its two memories, P=1, batch size 1,
single live tensor chain, synchronous read response and final-write ownership
contract. Arithmetic, parameters, quantization precision and FPGA constraints are
unchanged.

## Layout and compatibility

`TensorLayout` continues to describe logical shape and signed element width.
`control.StorageLayout`, next to the existing `ReadLayout`, describes physical
storage at elaboration: `Packed` or `ChannelSpaced(channelElements, channelStride)`.
The latter retains the producer's block geometry even after logical rank changes.
`StagePlan.inputStorage` and `outputStorage` describe materialized stage edges.
Convolution still writes with its original channel spacing; all other stored
stages write packed results. Equal strides and single-channel tensors normalize
to packed storage without changing capacity allocation.

Packed views preserve addresses for every supported consumer. Spaced flat
readers, including Linear and model-output drain, skip gaps incrementally.
Window/pooling and grouped readers conservatively require each logical channel
plane to match one physical block. Planning looks through all potential
element-wise/view tails to the next memory-backed consumer, so an intervening
ReLU or Requantize cannot hide an incompatible window traversal. Unsupported
views retain a stored compaction stage. Dynamic shapes, permutations, branches,
and P>1 execution remain unsupported.

For `simple_mnist`, `[8,26,26]` has blocks of 676 values at stride 784. Flatten
retains that geometry for a logical `[5408]`; Linear repeats addresses
`0..675, 784..1459, ...` for each output neuron with unchanged weight addresses.
The flat reader registers its physical address and increments by 1 within a
block or 109 across a gap. Logical feature and block-position counters reset on
each feature sweep. Registers advance only on accepted memory requests and
hold during stalls. No runtime division, remainder or multiplication is added
to this address path. Grouped legacy traversals retain their existing static
threshold/offset mapping.

For MNIST, MaxPool2 writes packed `[64,7,7]`; Flatten to `[3136]` preserves all
addresses. Its following Requantize changes scale and remains present, including
rounding, saturation, zero points and both register boundaries. It now chains
after MaxPool2 through the view. Consecutive views, initial views before a
memory-backed operator, final output views, and models consisting only of views
are supported. View-only models drain the loaded input with no stage launch,
destination write or ownership swap.

`StageScheduler` selects the first actual operator after initial view metadata
and reuses `NodeBuilder`'s existing stream aliases for tail views. A retained
copy still uses the original sequential read/write path. No memory-backed
operator is streamed behind another memory-backed operator.

Set `-Dnn2hl.eliminateViews=false` to retain stored shape stages while keeping
ordinary chaining. Set `-Dnn2hl.chainOperators=false` to retain one stored stage
per node. Both switches reach forked tests and FPGA generation.

## Functional evidence

Evidence is retained under `vivado/build/layout_views_20261015/`, separately from
the prior `operator_chaining_20261015/candidate2_divider_shift` baseline. The
`packed/` snapshot passed 19 focused cases before spaced support was added.
The `spaced/` implementation passed 38 focused cases; the broader affected
operator/controller run passed 80 cases. The final focused/model run passed all
41 cases, including additional deterministic compatibility and aligned-window
checks and all nodes of the isolated synthetic shape/quantization chain. CI's
compiled suite discovery matches its reviewed inventory, including TensorViewSpec.

Tests cover input bubbles, first/middle/final output stalls, stable responses,
accepted-request address progression, repeated feature/weight sweeps,
non-power-of-two blocks, stored fallback, reset with a held response, restart,
logical output shape, ownership swaps and final-write completion. Ordered
quantization-transition tests preserve intermediate rounding and saturation.

Existing model/node vectors are reused without retraining, extraction,
parameter edits or reference regeneration. MNIST uses its saved seed-42 integer
reference at requantization/Softmax precision 32/24; its reference manifest hash
is `ea953b7382c5af79b334fc3af10d45ce2ed04cad80036928580d7db9eb7332d7`.
The saved simple-MNIST reference is unseeded; its existing input vector is
preserved. Artifact and vector identities are recorded under `initial/`.
Simulation RTL snapshots are separate from the FPGA synthesis RTL.

| Model | Stored-view chained cycles | View cycles | Saved cycles |
| --- | ---: | ---: | ---: |
| MNIST | 4,708,073 | 4,701,797 | 6,276 (0.1333%) |
| simple MNIST | 163,069 | 157,659 | 5,410 (3.3176%) |

Each model passed one saved complete-model vector and every expanded node:
16 MNIST nodes and six simple-MNIST nodes. These are exact integer comparisons,
not a claim of eliminating the pre-existing integer/original-ONNX differences.
Cycle counts include the same initial idle clock, tensor loading, execution and
final accepted tensor output as the retained baseline.

The stored-view MNIST control reproduced 4,708,073 cycles exactly with
`nn2hl.eliminateViews=false`. The isolated `layout_views_chain_int8` fixture uses
the current `ci.generate_models.models` source under a separate artifact name.
Both seed-42 vectors pass all eleven nodes and complete-model integer comparison;
complete-model original-ONNX comparison also passes exactly (250 and 249 cycles,
with the initial idle clock counted only for the first transaction).

The older saved `ci_chain_int8` artifact was also attempted and rejected: its
Conv intermediate ReLU and final output both use `conv_relu`, causing a duplicate
tensor producer and a conflicting pooling input width. Disabling view elimination
reproduces the duplicate-producer failure. That existing artifact was left
untouched; the fresh CI-source fixture avoids the obsolete naming collision.

## FPGA comparison

The comparison uses FPGATop, 100 MHz/115200 baud, Vivado 2026.1 build 6511674,
`xc7a200tfbv484-1`, six threads and the existing board XDC. The saved baseline's
normal synthesis, opt, place, physical optimization and route sequence is reused
without new directives, exceptions, I/O constraints or a bitstream step.
Activation capacity remains 25,088 elements per buffer for MNIST and 6,272 for
simple MNIST, at eight stored bits. Parameter memories are unchanged.

Both saved FPGA candidates pass two complete UART requests, with exact tensor
values and serialized bytes, an 868-clock bit period, the same final guard,
bridge-fault assertion and restart without reset. Counters measure accepted
requests and writes on the actual saved FPGA RTL, independently of the Chisel
model-test RTL.

| Per-inference traffic | MNIST baseline | MNIST views | Simple stored views | Simple views |
| --- | ---: | ---: | ---: | ---: |
| Stage launches/completions | 9 | 7 | 3 | 2 |
| Stage output writes | 53,460 | 47,188 | 10,826 | 5,418 |
| Accepted reads, including output drain | 4,285,096 | 4,278,824 | 108,170 | 102,762 |
| Enabled RAM reads, including output drain | 3,938,600 | 3,932,328 | 108,170 | 102,762 |
| FPGA/UART request-response cycles | 11,599,997 | 11,593,721 | 7,054,993 | 7,049,583 |

Input loading's 784 writes are excluded. Final output drain's ten reads are
included. Disabled convolution-padding requests count as accepted reads but do
not enable RAM. MNIST removes 6,272 reads and 6,272 writes; simple MNIST removes
5,408 of each. UART cycle deltas equal the measured model cycle deltas. The
simple stored-view control was generated and simulated separately; restoring
default generation reproduced the candidate's five FPGA artifacts byte-for-byte.

| Routed MNIST metric | Retained baseline | Views |
| --- | ---: | ---: |
| Clock period | 10 ns | 10 ns |
| LUTs / FFs | 1,698 / 1,342 | 1,576 / 1,249 |
| BRAM tiles / DSPs | 131 / 19 | 131 / 19 |
| Setup WNS / TNS | +0.664 / 0 ns | +0.560 / 0 ns |
| Hold WHS / THS | +0.031 / 0 ns | +0.053 / 0 ns |
| Pulse-width slack | +4.500 ns | +4.500 ns |
| Setup / hold / pulse failing endpoints | 0 / 0 / 0 | 0 / 0 / 0 |

Normal synthesis reports 1,613 LUTs / 1,228 FFs for views, versus the retained
1,732 / 1,321 synthesis result. Routed savings are 122 LUTs and 93 FFs; memory
capacity, BRAM mapping and DSP count are unchanged. Setup margin decreases by
0.104 ns while retaining the requested 100 MHz closure. These measured resource
savings do not imply improved timing.

The new worst MNIST path is Conv1 parameter BRAM
`stage_0/conv/weightMem/data_reg/CLKARDCLK` to
`stage_0/conv/mac/accumulator_reg/B[7]`, with 5.396 ns data delay, 2.607 ns logic,
2.789 ns routing and one LUT level. The existing Conv parameter-hold selection
feeds the unchanged MAC/DSP input. DSP input setup and clock skew also contribute
to slack, so the shorter data delay is not directly comparable to the baseline's
requantization-to-memory cone as a timing improvement. No arithmetic or register
boundary was changed to improve this path.

All 3,944 routable MNIST nets are fully routed with zero errors. There are no
unclocked registers, unconstrained internal endpoints, combinational loops or
unsafe CDC paths. Effective XDC statements match the retained baseline exactly;
no timing exceptions are present. Existing RAM-output/collision methodology,
DSP-pipeline and board-voltage warnings remain, as do missing delays on RESET,
UART1_RX and UART1_TX. Closure refers to constrained internal paths; no physical
board operation, bitstream generation or programming is claimed.

Simple MNIST also meets routed 100 MHz timing: WNS +1.576 ns, TNS 0,
WHS +0.082 ns, THS 0 and pulse-width slack +4.500 ns, with no failing endpoints.
All 1,631 routable nets are fully routed with zero errors; internal timing
coverage and CDC checks pass. Candidate utilization is 616 LUTs, 542 FFs,
21.5 BRAM tiles and eight DSPs. These are candidate measurements, not a
simple-MNIST routed resource comparison. Its worst path is the unchanged Conv
parameter-BRAM-to-DSP input, 4.636 ns data delay and one LUT level.
The separately saved RTL includes the new registered spaced-address reader;
its FIRRTL traversal modules contain no divide, remainder or multiply operators.

The retained design's external I/O and board-property limitations apply to both
candidates. There is no formal-equivalence or board-frequency claim. The
planner intentionally retains compaction for reshapes that split/merge physical
blocks incompatibly with window/grouped traversal; broader layout inference and
arbitrary permutations are outside this change.

`comparison.json`, per-run commands/logs, source snapshots, simulation RTL, FPGA
RTL identities, protected-artifact checks and both sets of routed checkpoints
and reports remain under the evidence directory. The production arithmetic,
BlackBox resources, existing model/parameter/vector artifacts and external
constraints match their initial identities. No clock relaxation, implementation
directive change, retraining, or existing-reference regeneration was used.
