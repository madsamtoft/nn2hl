# Conv depth-one storage fix (Phase A)

## Scope and root cause

`ConvWindowStorage` partitions each of K row slots into P scalar banks of
`inChannels * ceil(inputWidth / P)` signed words. MNIST Conv1 has bank depths
4, 2, 1 and 1 at P=8, 16, 32 and 64 respectively. The preserved P=32
[off](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p32-0/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log)
and [on](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p32-1/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log)
worker logs report `Synth 8-2913`, `Synth 8-4767` and `Synth 8-4557` while
lowering singleton RAM writes. This is a storage-template synthesis failure.

## Implementation and timing contract

[ConvWindowStorage.scala](../src/main/scala/memory/ConvWindowStorage.scala)
selects the implementation at elaboration. Each depth-one bank has an
uninitialized signed `width`-bit storage register and an enabled signed read
response register. The existing delayed read-selection bit still resets false.
The depth-greater-than-one branch retains the original `SyncReadMem` statements.
No controller, arithmetic, activation memory, scheduling or public option changes.

For the edge accepting a write, the selected slot's masked banks capture data;
unselected banks retain their contents. For the edge accepting a read, the
selected bank's response register captures its stored word. The delayed select
makes that value visible during the following cycle, for capture by the snapshot
register at the next edge. There is no combinational bypass or added pipeline
stage. When read is disabled, the next cycle has no selected response and
`Mux1H` returns zero. There is no public response-valid port; the controller's
`snapshotPending` tracks the same one-edge latency, including padding metadata.

Reset clears response selection and controller ownership/validity; it does not
initialize row contents, read-response data or either snapshot array. Consumers
must refill and prepare a snapshot before replay after restart.
`BufferedConvControl` separates refill responses from snapshot requests and
asserts read/write exclusion with verification enabled. Same-bank simultaneous
read/write data remains outside the supported contract. No read-first,
write-first or bypass guarantee is added by this specialization.

## Modified files and focused checks

- Production: `src/main/scala/memory/ConvWindowStorage.scala`.
- Tests: [ParallelConvSpec.scala](../src/test/scala/generator/ParallelConvSpec.scala) (package `model`).
- This document.

The existing Conv suite now checks bank depths 1, 2 and 5, all slots and banks,
signed INT8 extrema, synchronous latency, disabled reads, disabled writes,
masked writes, repeated writes and reset/restart. Its snapshot overlap test adds
a depth-one shape with padding, row transitions, stalled replay, delayed external
responses, exact tap ordering and ownership cancellation/restart.

All new evidence is isolated under
[`build/conv-depth-one-phase-a`](../build/conv-depth-one-phase-a/).
The initial Treadle invocation passed direct storage and snapshot tests but was
stopped after reporting unsupported parameter-memory BlackBoxes. Complete
arithmetic regression uses Verilator. No references were regenerated.

## Execution, RTL and synthesis results

`sbt compile` passed. `model.ParallelConvSpec` passed all 56 tests under
the Verilator-configured invocation with verification enabled
(`focused-verilator.log`; tests without backend annotations use Treadle).
The eight additional memory/generator/execution suites passed all 135 tests
(`regression.log`): `TensorMemoryTest`, `BankedActivationMemorySpec`,
`MemoryPipeliningSpec`, `ParallelExecutionSpec`, `ParallelLinearSpec`,
`BankedReadDispatcherSpec`, `SharedConvSpec` and `StoredConvSpec`. Focused FIRRTL
shows signed `word` and `data` registers at depth one.

All six required saved-model runs passed exact integer outputs on the existing
strict one-vector `mnist_int8` cohort. No references were regenerated. All
artifact/reference hashes in the preserved scaling campaign still match.

| P | PIPELINING | Before inference | After inference | Conv1 cycles | Conv2 cycles |
|---|---:|---:|---:|---:|---:|
| 8 | 0 | 587545 | 587545 | 28267 | 452022 |
| 8 | 1 | 588143 | 588143 | 28269 | 452054 |
| 16 | 0 | 305161 | 305161 | 25128 | 226166 |
| 16 | 1 | 305714 | 305714 | 25130 | 226182 |
| 32 | 0 | 153223 | 153223 | 12582 | 113270 |
| 32 | 1 | 153538 | 153538 | 12584 | 113286 |

[`comparison.json`](../build/conv-depth-one-phase-a/comparison.json) records
exact equality of every stage, lane, parameter and delivery measurement against
preserved profiling logs: 77 lines at each P8 setting, 133 at each P16 setting
and 245 at each P32 setting. The optional P64/on run also matched all 469 lines. These include Conv cycles, physical activation reads,
read/write stalls, conflicts, padding and lane waits. P8/off additionally uses a
fresh baseline from the preserved original storage source, selected through sbt's `Compile / sources` setting without editing the
production file. All 77 measurements and 587545 cycles match exactly; the
production compilation was restored and passed afterward
([baseline comparison](../build/conv-depth-one-phase-a/before-p8-0-comparison.json)).
All Conv figures in the table match their baselines exactly.

The model command is `make test-model MODEL=mnist PARALLELISM=<P>
PIPELINING=<0|1> DUALPORT=false TEST_VECTORS=1 VERILATOR_JOBS=4`, with
`JDK_JAVA_OPTIONS=-Dnn2hl.profile=true` for profiling. The evidence directory's
`runs.json` records exact commands, exit codes and elapsed times.

### Generated RTL

[`rtl-comparison.json`](../build/conv-depth-one-phase-a/rtl-comparison.json)
compares the newly generated production board RTL against the preserved builds.
P16/on is identical after removing line comments; raw byte equality differs
because Chisel's source-location comments now point to the indented RAM branch.
Its Conv1 retains 48 depth-two arrays and Conv2 retains 48 depth-32 arrays.

Both P32 settings change only `ConvWindowStorage` after comment/whitespace
normalization: 96 depth-one arrays become 96 signed 8-bit data registers plus
96 enabled 8-bit response registers. The module interface is identical. The
96 depth-32 arrays in `ConvWindowStorage_1` are unchanged. No modules are added
or removed. All other modules, including MAC arithmetic, controller scheduling,
activation memories and arbitration, are unchanged after normalization.
Identical cycle/traffic measurements corroborate the unchanged interface timing.

### Synthesis results

P16/on completed standard board synthesis with zero errors and zero critical
warnings. Its mapped resources exactly match the preserved synthesis control:

| Configuration | LUT | FF | LUTRAM | BRAM tiles | DSP |
|---|---:|---:|---:|---:|---:|
| P16/on before | 51249 | 22314 | 4326 | 165 | 280 |
| P16/on after | 51249 | 22314 | 4326 | 165 | 280 |
| P32/off after (one worker) | 195517 | 33462 | 6890 | 213 | 520 |
| P32/on after (one worker) | 139635 | 39019 | 6892 | 213 | 520 |

The new [P16 utilization report](../build/conv-depth-one-phase-a/p16-1/vivado/board/reports/synth_utilization.rpt)
and [preserved control](../build/automatic-memory-pipeline/p16-v2/board/reports/synth_utilization.rpt)
are both synthesis-stage measurements, not routed utilization.
The initial P32/off run with two host synthesis processes passed the specialized
`ConvWindowStorage` module and RTL elaboration without the previous singleton-RAM
diagnostics. Vivado subsequently reported `Thrashing Detected!` in the configured 6 GiB VM
(8 GiB host, 8 GiB guest swap). That run was deliberately interrupted; its container exit 137
followed the requested stop and is not an RTL-error diagnosis. Its complete logs
and build tree remain under `p32-0/`.

The P32 retries use new `p32-0-serial/` and `p32-1-serial/` build roots and reuse
the exact same generated RTL. Only `FPGA_SYNTH_THREADS` changes from 2 to 1;
`FPGA_THREADS=2`, `FPGA_IMPL_THREADS=2`, synthesis directives, device, model,
precision and constraints remain unchanged. This limits host worker concurrency;
user-facing hardware `PARALLELISM`, `PIPELINING` and `DUALPORT` are unchanged.
Both P32 configurations completed synthesis with zero errors, zero critical
warnings and 497 warnings each. Both completed the full flow and report export.
The previous singleton-RAM errors are absent from both new worker logs.

The mapped singleton cache in both P32 configurations uses 515 logic LUTs and
1572 FFs, with zero LUTRAM, BRAM and DSP. Its source declares 1776 register bits
including the existing 96 valid bits and 144 snapshot bits; ordinary synthesis removes the
never-written column banks. No source lane pruning was introduced. The deeper
Conv2 cache uses 336 LUTRAMs and 4860 FFs. Source registers are not mapped counts.

P32/off's total 195517 LUTs are 145.26% of the device's 134600 LUT capacity. This
is a pre-implementation utilization limitation. P32/on uses 139635 LUTs, or
103.74% of capacity. Neither synthesis result establishes device fit or routed
timing; no place-and-route campaign was run. The singleton cache itself accounts
for 515 LUTs. There is no successful pre-fix P32 mapping from which to measure
an isolated area delta; the P16 before/after control remains exactly unchanged.

No assertion, warning limit or warning suppression setting was changed. Standard
Vivado repeated-message limits remain in effect; full standard logs are retained.

The standard board flow used Vivado 2026.1, `ShengtengMiniTop`,
`xc7a200tfbv484-2`, the existing 50 MHz input / 100 MHz PLL domain, full board
constraints and production `vivado/clocking/async_io.tcl`. Precision remained
requantization=32 and Softmax=24. No place/route or programming was performed.
Exact commands are in `runs.json` and `runs-serial.json`; mapped values and
cache hierarchy rows are collected in
[`resources.json`](../build/conv-depth-one-phase-a/resources.json).
The new [P32/off](../build/conv-depth-one-phase-a/p32-0-serial/fpga-synth.log)
and [P32/on](../build/conv-depth-one-phase-a/p32-1-serial/fpga-synth.log)
logs retain all standard diagnostics. Previous failed-build logs/checkpoints
were preserved.

## P64 result and remaining blocker

The optional P64/on saved-model run passed exact outputs at **79915 inference
cycles**, matching the preserved baseline. Conv1/Conv2 remained **8089/57588**
cycles; all **469** stage/lane/parameter/delivery measurement lines were identical,
including activation traffic and read/write stalls. Board RTL generation also
passed. The original interrupted simulation files are retained under
`p64-1/interrupted-simulation/`; resumed runs are recorded in
[`p64-1/runs-resumed.json`](../build/conv-depth-one-phase-a/p64-1/runs-resumed.json).

The new [P64 synthesis log](../build/conv-depth-one-phase-a/p64-1/fpga-synth-resumed.log)
reproduces **`Synth 8-6058`**, followed by failed-parent-module diagnostics. The
unused lane 32 output-valid check at `BufferedConvStage.scala:83` lowers to
`assert(1'h0)` under its inactive-lane guard. That production assertion remains
unchanged. This is the known separate blocker, not the singleton-RAM template
failure. No mapped P64 utilization is available from this failed synthesis.

## Acceptance and Phase B recommendation

Phase A's required criteria are met: singleton banks elaborate and map as
registers, deeper RAMs retain their implementation, 191 focused tests pass,
all six required saved-model configurations preserve exact outputs/cycles/
traffic/stalls, and P16/on plus both P32 settings pass standard synthesis.
No production assertion was disabled and no unrelated architecture was changed.
The optional P64 functional run also passes; its independent assertion blocker
is reproduced separately.

Proceed to Phase B only under a separate instruction, to address inactive-lane
elaboration and the known P64 assertion. Track P32's pre-implementation LUT
capacity limits as separate area/fit work; these results do not establish that
lane pruning alone will resolve them. Physical fit and routed timing require
future verification. No inactive-lane pruning or row-slot folding is included
in this change.
