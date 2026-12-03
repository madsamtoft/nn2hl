# Adaptive operator parallelism and Conv memory architecture

Investigation: 2026-10-31. Source authority: current production tree at
`5612721d3f6b92e2009709e158bb8c460e8f9cf0`, including the existing working-tree
changes. No production source, Makefile, flag, model, reference, constraint or
pipeline algorithm was changed. No elaboration, simulation or Vivado build was
run for this report. Counts below come from source arithmetic, read-only traversal
of existing emitted RTL, and retained reports; proposed behavior is unimplemented.

## 1. Executive summary

**Yes: requested P can become a maximum compute budget, with fewer stage-local
scalar chains and unchanged global activation memory. Compute count, assignment
stride, refill width and cache banking must first become distinct quantities.**
Passing a smaller number into today's single `lanes` argument would also change
transactions, parameter partitioning, row-cache geometry and scheduling. It is
not an isolated pruning operation.

The current buffered Conv broadcasts one prepared tap to its output-channel
lanes. **64 MAC lanes do not require 64 independent cache reads.** Its P column
banks support packed row refill writes; snapshot preparation uses one scalar
cache read per clock. Two register snapshots let preparation/refill overlap MAC
replay, while refill and snapshot RAM reads remain mutually exclusive.

Ranked implementation recommendation:

1. **Depth-one register specialization (C)** as the smallest storage-inference
   correction, preserving all ports and latency. It addresses the observed P=32
   RAM-template failure; it does not fix the P=64 unused-lane assertion.
2. **Prune zero-work scalar chains (A)** while keeping global packet width and
   existing work assignment stride. This structurally avoids assertions belonging
   to nonexistent work, reduces elaboration, and may reduce residual control.
   Empty lanes already allocate no parameter ROM, and synthesis can remove their
   arithmetic, so do not promise corresponding DSP/BRAM savings.
3. **Evaluate folding row-slot identity into the cache address**, retaining P
   column banks and the same refill rate. Today's K separate row-slot arrays per
   column are unnecessary for its single-slot-at-a-time access. This can reduce
   local array count by K without splitting responses. It is a useful simpler
   alternative before narrowing refill bandwidth.
4. **Adaptive column banking (B), then a limited combined design (D)** only when
   synthesis/traffic evidence justifies it. Fewer single-write banks generally
   mean slower refill or a response-splitting/wider-word adapter. Do not make this
   an automatic performance claim or introduce extra public configuration flags.

At P=64 the source instantiates 256 Conv/Linear MAC cores, of which 86 have no
assigned outputs: 32 Conv1 and 54 Linear2. Pruning would leave 170 useful MAC
cores, but these are **elaborated counts, not 86 measured removable DSP blocks**.
The shared P=64 fabric and its arbitration remain necessary for other stages.
Neither P=32 nor P=64 has completed standard synthesis/routing in the saved
scaling campaign. Timing/resource improvements remain unmeasured.

## 2. Current architecture and source authority

The four requested background reports were inspected:
[regression](parallelism-regression-investigation.md),
[Conv overlap](buffered-conv-overlap-optimization.md),
[automatic pipeline](automatic-memory-pipelining.md), and
[scaling](automatic-memory-pipelining-scaling.md).
The regression report describes the older serialized snapshot/replay scheduler;
its original cycle attribution must not be applied to today's double snapshots.
The overlap report's historical eleven-cycle same-row cadence is also not a
universal current bound: the producer now skips `waitFree` when the alternate
entry was already free. The current test specifies ten-clock snapshot initiation
for its fast nine-tap case, without a combinational release bypass
([control:151](../src/main/scala/control/BufferedConvControl.scala#L151),
[test:113](../src/test/scala/generator/ParallelConvSpec.scala#L113)).
The serialized-cache paragraph in `docs/architecture.md` is older than the source.

```mermaid
flowchart LR
  F["One global ping-pong fabric: G lanes, G scalar banks per buffer"]
  F -->|"ordered refill response, up to R values"| C["Conv producer: row tags + local cache"]
  C -->|"one synchronous tap read per cycle"| S["Two T-value register snapshots"]
  S -->|"same scalar operand"| M["C active output-channel chains + dedicated parameters"]
  M --> Q["Per-chain result queues + addressed G-wide packet"]
  Q -->|"enqueue; physical commit follows"| F
  O["Other stages: pooling, Linear, scalar Softmax"] --> F
  F --> O
```

All stages exist simultaneously, even though the executor activates only one at
a time. Arithmetic is not shared between mutually exclusive stages. The requested budget
is a per-stage lane cap, not a cap on the sum of all instantiated MACs; a single
chip-wide MAC budget would require a separate resource-sharing architecture. The two
global activation buffers are shared; row caches, snapshots, parameter owners,
cores and queues are stage-local. P=1 remains a distinct legacy executor.

| Boundary | Current behavior / source |
|---|---|
| User and physical wrapper | `PARALLELISM` is passed through `ModelTop` to the executor and the UART packer/serializer. It fixes model tensor-packet width; Mini pins/clock do not change ([ModelTop:21](../src/main/scala/top/ModelTop.scala#L21), [FPGATop:48](../src/main/scala/top/FPGATop.scala#L48)). |
| Semantic planning | `SchedulingPlan.build` has no requested-P argument; it derives layouts, stages, capacity and storage width. `Window.parallelism=1` is a placeholder, not a selected compute budget ([plan:55](../src/main/scala/generator/SchedulingPlan.scala#L55), [semantics:80](../src/main/scala/generator/NodeSemantics.scala#L80)). |
| Stage selection | `BankedStageScheduler.lanes` returns P for supported parallel heads, one for Softmax. It does not inspect work count ([stage:11](../src/main/scala/generator/BankedStageScheduler.scala#L11)). Conv uses `BufferedConvStage`; other heads use the direct stage ([stage:186](../src/main/scala/generator/BankedStageScheduler.scala#L186)). |
| Replication | Every stage gets global P, and every parallel stage currently gets P scalar `StageScheduler` instances ([executor:100](../src/main/scala/generator/BankedModelExecutor.scala#L100)). Each instance constructs its own scalar operator and fused tail ([chain:28](../src/main/scala/generator/StageScheduler.scala#L28)). |
| Memory and completion | One `BankedActivationMemory` has four slots, two buffers and global P transaction positions. Stage drain is distinct from physical commit; only the global completion barrier advances ownership ([executor:44](../src/main/scala/generator/BankedModelExecutor.scala#L44), [executor:135](../src/main/scala/generator/BankedModelExecutor.scala#L135)). |

## 3. Actual Conv row cache and snapshot implementation

Let K be kernel height/width, W input width, I input channels, C output channels,
w input bit width, G requested/global P, and T=I*K*K. Currently local banks B,
refill width R, and the `lanes` constructor argument all equal G.

### Storage, addressing and latency

| Component | Declaration, capacity and ports | Lifetime, latency and P dependence |
|---|---|---|
| Row data | K*G separate `SyncReadMem(I*ceil(W/G), SInt(w.W))` arrays. Each array has one enabled synchronous read and one conditional write declaration. Allocated bits `K*G*I*ceil(W/G)*w`; useful row pixels `K*I*W*w` ([storage:13](../src/main/scala/memory/ConvWindowStorage.scala#L13), [storage:34](../src/main/scala/memory/ConvWindowStorage.scala#L34)). | Up to G writes into one selected row slot per accepted refill response; **one scalar read total** is selected per snapshot issue. Read data is available after one edge. No data-array reset. Array count and padding depend on G, not MAC demand. |
| Read qualification | One `RegNext(select,false)` per slot/bank, with `Mux1H` over returned data. SyncReadMem lowering also carries enabled read-address state; this is not a separate extra logical read cycle ([storage:36](../src/main/scala/memory/ConvWindowStorage.scala#L36)). | Select is `read && readSlot==slot && readBank==bank`. Reset clears return qualification. Disabled RAM output is not assumed stable/valid. K*G qualification bits before optimization. |
| Window data | `Seq.fill(2)(Reg(Vec(T,SInt(w.W))))`: **two independent unreset register vectors**, 2*T*w bits, each with indexed write and indexed combinational replay selection ([storage:44](../src/main/scala/memory/ConvWindowStorage.scala#L44)). | One tap captured per cycle into a free entry. A completed entry can supply the same tap to every active MAC; it is not duplicated per lane or bank. Size is independent of G. Dynamic indexing creates decode/mux logic. |
| Snapshot response metadata | `RegNext(issueSnapshot)` plus enabled index, in-bounds and destination-entry registers ([control:120](../src/main/scala/control/BufferedConvControl.scala#L120)). | RAM read issued on one edge; following snapshot capture uses aligned returned data, or zero for padding. Final capture publishes ready. No local response backpressure; producer drains pending read before refill. |
| Ownership / coordinates | Two reset `prepared` flags, producer/consumer entry bits, producer ox/oy/ic/ky/kx/index, consumer position/tap/group ([control:35](../src/main/scala/control/BufferedConvControl.scala#L35)). | A published snapshot stays immutable across all output-channel groups and partial lane acceptance. Group width depends on `ceil(C/G)`; most geometry state is P-independent. An entry releases on final tap/group acceptance, not on downstream result commit. |
| Row validity / tags | K unreset height-width tag registers and K reset populated bits, plus selected slot and row scanner ([control:38](../src/main/scala/control/BufferedConvControl.scala#L38)). | Tags become authoritative only after the last refill response for a row has been accepted and written. Eviction chooses an invalid/outside-window slot; replay is safe after eviction because it uses a complete snapshot. |
| Refill metadata | Depth-four Queue containing word, G mask bits and last ([control:73](../src/main/scala/control/BufferedConvControl.scala#L73)). Data capacity `4*(max(1,ceil(log2(I*ceil(W/G))))+G+1)` bits, excluding Queue control. | Reserved with accepted global request; consumed with ordered response. Response writes cache on that same acceptance edge. Local cache writes are not delayed beyond response acceptance today. |

The formulas and accesses are explicit:

- Refill word `loadChannel*ceil(W/G)+loadWord`; column `loadWord*G+l`.
  Enabled lane iff column<W. Global address is
  `loadChannel*inputChannelStride + row*W + column`.
- Snapshot bank is `sx mod G`; snapshot word is
  `ic*ceil(W/G)+floor(sx/G)`; tagged row chooses slot. Power-of-two G makes
  this a low-bit select and shift, **not a runtime divider**
  ([control:79](../src/main/scala/control/BufferedConvControl.scala#L79),
  [control:125](../src/main/scala/control/BufferedConvControl.scala#L125)).
- Refill writes only the selected slot and enabled column banks. Padding taps
  issue no RAM read and capture zero with the same response metadata latency.
- The producer issues T taps in successive snapshot-request clocks and drains
  the last response before another cache phase. The consumer replays a ready
  register snapshot independently, advancing only when every active lane has
  accepted that tap ([stage:31](../src/main/scala/generator/BufferedConvStage.scala#L31)).

### Collision and reset contract

Refill and snapshot RAM reads are mutually exclusive by the producer FSM and an
optional verification assertion ([control:190](../src/main/scala/control/BufferedConvControl.scala#L190)).
They are not arbitrated simultaneous accesses. Do not assume a read-during-write
value from `SyncReadMem`; the schedule avoids relying on one. Replay can overlap
refill because snapshots use different storage. Reset invalidates ownership,
row validity and pending responses, not stored pixel/snapshot bits. Stage reset
while inactive cancels work; validity must fence stale data on every restart.

### Declared storage versus mapped hardware

These local RAMs have no forced BRAM attribute. **Existing mapped Conv caches use
distributed RAM and FFs, not BRAM.** Retained routed hierarchy entries below
include row data, snapshots, read state and selection; they do not isolate only
pixel arrays. LUTRAM figures count LUTs used as RAM, not memory bits.

| Historical run / cache | Total LUTs | LUTRAM LUTs | FFs | RAMB36 / RAMB18 |
|---|---:|---:|---:|---:|
| P8 overlap, Conv1 | 398 | 144 | 216 | 0 / 0 |
| P8 overlap, Conv2 | 2,025 | 288 | 4,776 | 0 / 0 |
| P16 corrected pipeline, Conv1 | 632 | 288 | 240 | 0 / 0 |
| P16 corrected pipeline, Conv2 | 2,052 | 252 | 4,860 | 0 / 0 |

Sources: [P8 hierarchy](../build/conv-overlap/vivado/board/reports/route_hierarchy.rpt),
[P16 hierarchy](../build/automatic-memory-pipeline/p16-v2/board/reports/route_hierarchy.rpt).
These are different historical configurations, not a controlled area delta.
Their cache geometry agrees with the source inventory. No completed mapped
P32/P64 cache exists. Registers declared in Scala are not an exact post-route FF
count; unused columns and constant metadata can be optimized away.

## 4. Effective parallelism by operator and fused stage

A nonempty assignment is a static scheduling fact, not an observed active-lane
counter. It also does not establish the minimal compute needed to meet a target
latency: cache preparation, handshakes and memory stalls may dominate first.

| Supported head / operation | Independent work under today's scheduler | Maximum nonempty scalar chains | Excess generated today |
|---|---|---|---|
| Buffered Conv | Complete output channels, shared spatial window and ordered T-tap reduction | `min(G,C_out)` | Yes; all G cores, fused tails, result queues, acceptance bits and output tracking are declared. Empty parameter ROM branches are skipped. |
| Linear | Complete output features, each with a complete ordered feature sweep | `min(G,outFeatures)` | Yes; all G chains/traversals/results. Empty lane has no weight/bias ROM but still constructs a scalar `Linear` and assertions. |
| MaxPool | Complete output elements across channels **and spatial positions** | `min(G,C_out*H_out*W_out)` | Yes if the tensor has fewer outputs than G; each reduction remains scalar. Output-channel count alone is an incorrect cap. |
| Standalone ReLU, Requantize, Tanh | Independent logical elements | `min(G,outputElements)` | Yes if fewer outputs; scalar arithmetic / lookup and transport can remain before synthesis. |
| Softmax | Current single scalar chain performs all complete normalization groups through three input passes | **1** | Already only one compute chain. Its stage's dispatcher and global-format packets still use G. Multiple groups do not automatically create multiple current schedulers. |
| Flatten / Reshape | Logical aliases when compatible; no scalar arithmetic | **0** for eliminated view; `min(G,elements)` copy lanes when materialized | Eliminated aliases add no module. A required stored view/compaction traverses elements. |
| Fused element-wise / view tail | Same accepted results as the memory-backed head, preserving order and exact quantization steps | Head's nonempty assignments | Tail is repeated per instantiated head chain; it should be pruned with that chain, not independently resized within the stream. |

Authority: [stage selection:11](../src/main/scala/generator/BankedStageScheduler.scala#L11),
[direct assignments:73](../src/main/scala/generator/BankedStageScheduler.scala#L73),
[traversal:29](../src/main/scala/control/LaneTraversal.scala#L29),
[pool traversal:58](../src/main/scala/control/LaneTraversal.scala#L58),
[parameter ownership:59](../src/main/scala/generator/LinearParameterBanks.scala#L59),
[Softmax construction:186](../src/main/scala/generator/NodeBuilder.scala#L186).
Add, Sigmoid, LeakyReLU and residual graphs are not supported execution heads;
extraction recognition is not hardware support.

Select effective compute **per execution stage**, using its head's actual work
assignment and applying that selection to the complete scalar chain. Existing
fusion only appends shape-preserving element-wise operations/views; it does not
fuse Conv and Pool or two memory-backed reductions into one stage
([StagePlan:24](../src/main/scala/generator/SchedulingPlan.scala#L24),
[grouping:89](../src/main/scala/generator/SchedulingPlan.scala#L89)).
MNIST's Pool2 stage includes Flatten and an explicit input-scale Requantize tail;
these retain Pool2's element assignment, not ten lanes because a later classifier
has ten outputs. Unchained operators must be analyzed as separate stages.

### Non-power-of-two compute counts and assignment stride

`min(64,10)=10` is useful, but cannot simply replace P in every constructor.
`LinearLane`, `LaneTraversal`, the dispatcher, and buffered Conv currently require
power-of-two lane/stride arguments; buffered Conv also requires at least two.
Rounding ten down to eight adds a second feature sweep; rounding up to sixteen
retains six empty chains. Neither is exact zero-work pruning.

The smallest route is to keep **assignment stride S=G** and instantiate only
nonempty original lane IDs. Ten useful Linear2 chains then retain IDs 0..9 in
64-wide packets; the omitted IDs never had work. Keep power-of-two address
banking separate. A stage with just one useful chain inside a banked model must
not accidentally switch the entire executor to its legacy P=1 path. More general
reassignment with S different from G is a separate scheduling change, even when
it eventually gives the same numerical outputs.

## 5. Shared versus stage-local hardware

| Scope | Present resources | What can shrink independently? |
|---|---|---|
| Model-global | Two activation buffers; read/write reservation slots; per-bank issue, selection and response assembly; stage-selection mux; final gather; model tensor ports | Keep G for this MNIST graph: Pool/Linear1 need G-wide service. Pruning Conv1/Linear2 cannot remove globally reachable bank/packet positions. |
| Per buffered Conv stage | Row cache, row tags/producer, two snapshots/ownership, acceptance mask, result packet, parameter partitions | Compute chains/result queues can shrink independently **after separating arguments**. Row cache depends on refill/snapshot schedule, not output-channel count. Snapshots remain T-wide, two entries. |
| Per direct stage | Dispatcher, traversal, scalar chains, result packet | Can use fewer logical requesters with a fixed G-wide fabric adapter. Narrowing compute does not automatically narrow existing dispatcher storage. |
| Per lane | Scalar operator and fused tail; lane-local parameter progress, output ordinal/count, acceptance; depth-two addressed-result Queue | Remove owners with zero assignments. Preserve live lanes' last flags, queue capacity and handshake timing. |
| Per physical bank | Activation `SyncReadMem` or optional dual-port RAM; eligibility/slot selection, pending response metadata, write lane selection | Global G banks remain; local Conv arrays can be reorganized independently. |

The fabric accepts sparse masks. A requester position is a **packet entry with
an address**, not a permanently wired bank. A ten-requester stage can zero-fill
unused entries, and those ten entries can still address any global bank
([BankedActivationIO:7](../src/main/scala/memory/BankedActivationIO.scala#L7)).
Response lane positions and caller tags must match those accepted entries;
inactive positions must not consume credits or await a physical read.

Global bank/address mapping is `bank = address mod G`, `row = floor(address/G)`
for scalar banks ([ActivationBanking:31](../src/main/scala/memory/ActivationBank.scala#L31)).
The **tensor's physical address** comes from `StorageLayout`, which depends on
tensor geometry, not G. Changing local compute count need not reformat tensors
if the same logical identities and physical addresses are produced
([layout:21](../src/main/scala/control/ReadLayout.scala#L21),
[address mapping:121](../src/main/scala/control/LaneTraversal.scala#L121)).
Changing compute stride requires updating all corresponding result/parameter
indices; it is not safe to update only a loop bound.

`BankedReadDispatcher(capacity,G,...)` presently creates G operand FIFOs and
credit counters even for scalar Softmax, a two-packet request Queue and a
`max(4,2G)`-deep metadata Queue
([dispatcher:14](../src/main/scala/generator/BankedReadDispatcher.scala#L14)).
A future logical-requester count N could narrow local credits/FIFOs/metadata
while keeping packet width G. Initially retain the same transaction queue depth
and response capacity to avoid changing stalls. This is a distinct improvement
from omitting scalar cores. There is no separate local Conv read arbiter to
remove: refill is one ordered stream; local snapshot reads select exactly one
slot/bank; MAC input advancement is an all-active-recipient reduction.

Retaining G physical banks is a scope/performance-preservation choice, not proof
that G is the minimum physically necessary bank count. A live compute lane does
not imply a distinct activation read every cycle (Linear can broadcast). A
smaller global bank count could be functionally possible with a redesigned
translation/port scheduler and more conflicts, but would require a separate
throughput and mapping investigation; local pruning alone provides no such proof.

Global fabric arbitration still has G possible packet entries per physical
port, four reserved slots and per-lane result assembly. Because different stages
make those positions live, static zeros from just one stage do not shrink it
([fabric:80](../src/main/scala/memory/BankedActivationMemory.scala#L80),
[read selection:123](../src/main/scala/memory/BankedActivationMemory.scala#L123),
[write selection:248](../src/main/scala/memory/BankedActivationMemory.scala#L248)).
Optional dual-port activation memory changes banks to G/2 with fixed requester
halves; a compacting adapter must preserve that port eligibility. This report's
MNIST inventory and evidence use the default scalar-bank layout.

## 6. Explanation of the high-P blockers

The current source hashes match the production-source snapshot saved in the
[scaling evidence](../build/automatic-memory-pipeline/scaling-20261031T164746Z/).
The three blockers are separate; no new builds were needed to identify them.

### A. Depth-one local memories

Conv1 has I=1,W=28,K=3. Its local array depth is `ceil(28/G)`: 4,2,1,1 at
G=8,16,32,64. Conv2 has I=32,W=14, giving depths 64,32,32,32; it does not become
depth-one. The P=32 off/on worker logs reject `ram_64_reg` through `ram_95_reg`
in Conv1's third row slot with `Synth 8-2913`, preceded by constant-address /
one-word fallback diagnostics and `Synth 8-4557` saying the RAM cannot dissolve
because of more than one write. This is Vivado's diagnostic for the lowered
netlist; the Chisel source declares **one conditional write per array**, not an
intentional multiwriter cache. A detailed tool-internal explanation is not proven
by that message alone.

[Off worker log](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p32-0/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log),
[on worker log](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p32-1/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log).
Neither run reaches placement or routing. Do not infer that all local banks
require BRAM, or that P=32 exceeds the FPGA's resource capacity.

### B. Inactive Conv1 lanes

At G=64, Conv1 still constructs 64 cores and 64 result queues. Parameter ROMs
exist only when `laneGroups>0`; cores and output assertions sit outside that
Scala condition ([Conv stage:43](../src/main/scala/generator/BufferedConvStage.scala#L43)).
Lanes 32..63 have no channels, so `count < laneGroups*plane` becomes false.
The generated lane-32 `assert(1'h0)` is under output-fire/reset guards, but Vivado
reports `Synth 8-6058` before eliminating the idle lane. There are nine total
errors including hierarchy/command failures. The saved enabled simulation passes
and reports no traffic on those 32 lanes; this does not prove all-schedule
unreachability, but it is not an observed runtime assertion failure.

[RTL excerpt](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p64-1/assertion-rtl-excerpt.txt),
[worker log](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p64-1/vivado/board/project/nn_mnist_int8.runs/synth_1/runme.log).
Omitting nonexistent lane owners removes that impossible count assertion
structurally, while retaining every active-lane assertion and aggregate output
checks. It should not be replaced by disabling assertions. P=64 stops at this
assertion before a P=64 depth-one inference result is available.

### C. Scala/FIRRTL memory pressure

Disabled P=64 board generation explicitly exhausted its 4 GiB Java heap in
FIRRTL `InferTypes`. An 8 GiB retry was intentionally stopped after more than
20 minutes including a pause, with nearly full old-generation heap and repeated
full collections; it did **not** terminate with a second OOM exception. The host
has 8 GiB physical RAM. Enabled P=64 emitted RTL with the 8 GiB allowance and
passed simulation. These are observed tool outcomes, not a measured attribution
of peak heap to specific modules.

Concrete source contributors extend well beyond idle MACs:

- All four Conv/Linear stages construct G chains, and stage-local queues and
  traversal are replicated even where assignments are empty.
- Each Linear lane calls the **whole** `LinearParameterBanks.partition` and then
  selects its vector ([NodeBuilder:143](../src/main/scala/generator/NodeBuilder.scala#L143)).
  FC1's 401,408 weights are visited across G repeated partition calls: about
  25.69 million element selections at G=64. This is temporary host work/reference
  copying, not 64 physical copies of the parameter tensor. Buffered Conv partitions
  once outside its lane loop. Hoisting reusable partition data is a future
  elaboration optimization; no quantified heap saving is established.
- The disabled fabric builds duplicate-mask reductions across slot, bank, lane
  and candidate-lane loops: O(S*G^3) source terms. It shares pairwise row
  comparisons, but still constructs wide selection/reduction expressions
  ([fabric:113](../src/main/scala/memory/BankedActivationMemory.scala#L113)).
  The enabled candidate path uses O(S*G^2) lane/address comparisons for this part.
  These are source-complexity counts, not independent gates or measured memory.
- Write-conflict checks, response fanout/masks and dispatcher metadata remain
  quadratic. Candidate metadata itself also grows quadratically.

As a scale indicator, retained enabled board SV grows from 284,488 lines /
22,849,465 bytes at P32 to 749,851 lines / 65,194,989 bytes at P64. Text size is
not peak compiler memory and does not identify the allocation bottleneck.

Pruning 86 empty MAC owners cannot remove the model-global fabric or FC1's live
64-lane work. It cannot be assumed to cure disabled P=64 FIRRTL heap exhaustion.

## 7. Architectural alternatives

| Option | Correctness / implementation | Expected cycle impact | Cost, synthesis and timing implications |
|---|---|---|---|
| **A: zero-work chain pruning** | Low-to-moderate risk if original lane IDs/stride, packet width and live queue capacities stay fixed. Must cover start, fused tails, lane-local final flags, sparse writes and drain. | Structurally capable of preserving current cycles: removed lanes were never recipients or valid result producers. Exact counts need regression, not a new prediction. | Fewer elaborated MACs, fused operators and result/control structures; resolves nonexistent Conv-lane assertion. Parameter ROM capacity already omits empty assignments. Global arbiter/cache banking unchanged; physical DSP savings may be zero where synthesis already trims idle paths. |
| **B: adaptive local column banks** | Moderate-to-high risk when B differs from refill width R: new mapping and possibly response buffering/serialization. Compute C can remain unchanged. | One scalar snapshot tap/clock is sufficient for current broadcast. Refill can slow when B<R; hiding that cost is workload-dependent. | Can cut array count/padding and local read selection. Single-write narrow banks do not magically accept R distinct values per cycle. Wide-word or multiport alternatives have different mux/mask and inference costs. No routed timing evidence. |
| **C: depth-one register specialization** | Lowest storage risk: retain masks, one-edge read response, reset-valid behavior and refill/snapshot exclusion. Do not substitute a zero-latency bypass. | Intended to preserve refill/snapshot schedule exactly. Must verify enabled read alignment and restart. | Changes inferred storage form for singleton arrays only. FF/read-selection cost may increase or decrease; not guaranteed BRAM savings (mapped caches already have none). Fixes depth-one template, leaves excess banks and idle cores. |
| **D: combined separation** | Useful destination if introduced incrementally: stage-local C, independent R/B, fixed global G, unchanged optional memory pipeline. Highest risk if implemented in one change. | A/C can preserve cycles; B requires its own budget/measurements. No optimized cycle counts measured. | Better ownership and elaboration scaling, but new queueing/crossbars and a broad runtime-configurable system are unnecessary. Keep decisions static and avoid duplicating global arbitration locally. |

### B1. Fold row slots into the address before narrowing columns

Today one refill response writes **one** `writeSlot`, and one snapshot read
selects **one** `readSlot`. There is no simultaneous demand for the K memories
of the same column. Thus, for each column bank b, an alternative is one array
of depth `K*I*ceil(W/B)` with address
`slot*(I*ceil(W/B)) + channel*ceil(W/B) + word`.
Retain B=R=G initially. One write per bank and one selected scalar read per cycle
suffice; the current schedule still excludes read/write overlap. The controller's
row tags, snapshot ownership, refill metadata and two register snapshots can stay
conceptually unchanged. No refill response splitter is required.

For Conv1 this changes depth 1 to depth 3 at P32/P64, and K*G arrays to G, while
keeping padded data capacity and refill throughput identical. Across two MNIST
Convs, source array count falls from 6G to 2G. K=1 can still yield depth one, so
C remains a general fallback. Slot-address arithmetic and memory mapping change;
smaller read selection may help timing but deeper bank addressing can add delay.
This is a reasoned alternative, **not a synthesized fix or measured saving**.

### B2. Fewer single-write column banks

Example, not a selected policy: Conv1 B=16 and Conv2 B=8 at G>=16, retaining
one w-bit write per bank. Their depths become 2 and 64, and allocated row storage
is 768 and 12,288 bits. Current two-snapshot sizes do not change.

Two implementation choices have different contracts:

- Set refill width R=B, zero-fill other global packet positions, and update
  column stride / local bank / word arithmetic to B. Current request/response
  bandwidth shrinks; existing global buffers/bank mapping stay G-wide.
- Retain R=G, accept a wide response into storage, then write its values over
  multiple local subcycles. Hold valid/payload or reserve a buffer until every
  slice is stored. The row's populated tag must follow final **local write**,
  not merely the last global response. Metadata/ready/credit and reset cancellation
  must include this buffered work. This is more than changing a bank count.

For the current row-aligned loader, G>=32 gives at most 28 useful Conv1 or 14
useful Conv2 pixels per response, rather than 64 actual writes. With B16/B8,
both rows need two local write rounds. One narrow bank cannot simultaneously
write two different rows/words. Keeping the same number of memory data ports is
insufficient to claim preserved refill rate.

A third choice packs multiple pixels into each bank word and uses wider masked
writes / subword reads, or uses explicit small register arrays. It can retain
wide response acceptance, but changes storage shape, write masks, read selection
and synthesis mapping; wide banks can still be depth-one. Additional write ports
also do not automatically infer an acceptable FPGA RAM. A whole-row register
organization is viable for small rows but may exchange LUTRAM for many FFs and a
large scalar tap mux. None is required merely because C=64.

## 8. MNIST source / emitted-RTL hardware inventory

Geometry from the unchanged `artifacts/mnist_int8/model.json`:
Conv1 `1x28x28 -> 32x28x28`, K3; Pool1 `32x14x14`;
Conv2 `32x14x14 -> 64x14x14`, K3; Pool2 `64x7x7`;
Linear1 `3136 -> 128`; Linear2 `128 -> 10`; Softmax 10.
Storage width is 8, global capacity 25,088, global address width 15.
Each scalar Conv/Linear owns one reused MAC, not one MAC per tap/feature
([Conv:45](../src/main/scala/operators/Conv.scala#L45),
[Linear:51](../src/main/scala/operators/Linear.scala#L51)).

Counts were checked by recursively traversing instantiated module types from
`ShengtengMiniTop` in existing SV (not by counting module definitions):
[P8](../build/conv-overlap/rtl/ShengtengMiniTop.sv),
[P16](../build/automatic-memory-pipeline/p16-v2-rtl/ShengtengMiniTop.sv),
[P32](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p32-1/rtl/ShengtengMiniTop.sv),
[P64](../build/automatic-memory-pipeline/scaling-20261031T164746Z/p64-1/rtl/ShengtengMiniTop.sv).
P8 is an older non-pipelined build with the same listed cache/replication
geometry. P16/P32/P64 are enabled-pipeline evidence. No new RTL was emitted.

### Computation and queues, before synthesis

| Requested G | Conv MACs / inactive | Linear MACs / inactive | Total MACs / useful | MaxPool cores | Scalar chains / depth-2 result Queues | Chains after A |
|---|---:|---:|---:|---:|---:|---:|
| 8 | 16 / 0 | 16 / 0 | 32 / 32 | 16 | 49 | 49 |
| 16 | 32 / 0 | 32 / 6 | 64 / 58 | 32 | 97 | 91 |
| 32 | 64 / 0 | 64 / 22 | 128 / 106 | 64 | 193 | 171 |
| 64 | 128 / 32 | 128 / 54 | 256 / 170 | 128 | 385 | 299 |

Current scalar chains/result Queues = `6G+1` (six parallel heads plus one
Softmax). Each result Queue has two 23-bit addressed values: 46 data bits,
excluding queue control. A removes 0/6/22/86 such Queues, or
0/276/1,012/3,956 declared data bits. This is not equivalent to measured FF saving;
Queues can map to distributed RAM, and empty ones can already disappear.
Conv has G acceptance bits per stage; only Conv1 G64 can lose 32 by A.
Each Conv stage also has G-way dequeue/mask/packet construction and busy reduction;
pruning narrows the contributing reductions even if packet width stays G.
The same principle applies to direct-stage result masks.

MNIST also constructs 3G ReLU instances and 5G Requantize instances through
its fused chains (including Pool2's Requantize tail). Pruning idle MAC chains
removes their tails too: at G64, 32 ReLUs and 86 Requantizes at source level.
These are not additional MAC counts or guaranteed removable DSP counts.

### Parameters and ROM selection

| G | Conv1 weight+bias owners | Conv2 owners | Linear1 owners | Linear2 owners | All `ParameterMemory` owners | Underlying <=4096-word ROM chunks |
|---|---:|---:|---:|---:|---:|---:|
| 8 | 16 | 16 | 16 | 16 | 64 | 160 |
| 16 | 32 | 32 | 32 | 20 | 116 | 212 |
| 32 | 64 | 64 | 64 | 20 | 212 | 308 |
| 64 | 64 | 128 | 128 | 20 | 340 | 404 |

Only nonempty lanes allocate owners. Each parameter occurs once in partitioned
ROM data; increasing G changes fragmentation/selection and port count, not model
parameter capacity: 421,408 INT8 weights and 234 INT32 biases (3,378,752 data bits).
A eliminates **zero additional parameter owners or parameter values** for these
empty assignments. Buffered Conv uses dedicated per-channel-lane ROMs with no
parameter arbiter; the retained `ConvParameterDelivery` arbiter belongs to the
old direct-Conv path and is not instantiated in this production buffered graph.

FC1 weight chunks alone are 104/112/128/128. Their per-lane maximum depths are
50,176/25,088/12,544/6,272 words. Biases and Conv/Linear2 weights fit one chunk
per nonempty owner. Parameter bank-tag register and response mux exist only for
multi-chunk owners: FC1 tag width is 4/3/2/1 bits per lane. Enabled one-edge read
alignment remains unchanged ([ParameterMemory:73](../src/main/scala/memory/ParameterMemory.scala#L73)).
`ram_style="block"` in [the ROM resource:14](../src/main/resources/ParameterMemory.v#L14)
is an inference request, not one BRAM tile per owner/chunk.

### Row data, snapshots and local read selection

| G | Conv1 arrays x depth | Conv1 padded bits | Conv2 arrays x depth | Conv2 padded bits | Total arrays | Snapshot bits, both stages |
|---|---|---:|---|---:|---:|---:|
| 8 | 24 x 4 | 768 | 24 x 64 | 12,288 | 48 | 4,752 |
| 16 | 48 x 2 | 768 | 48 x 32 | 12,288 | 96 | 4,752 |
| 32 | 96 x 1 | 768 | 96 x 32 | 24,576 | 192 | 4,752 |
| 64 | 192 x 1 | 1,536 | 192 x 32 | 49,152 | 384 | 4,752 |

Snapshot bits = `2*9*8 + 2*288*8 = 144+4608`. Useful row data is only
672+10,752=11,424 bits. The source pads every column bank to uniform depth;
when G>W many entire column banks are unreachable. Existing mapping can trim
padding; do not count all of it as recovered silicon. Read-return selection
has K*G alternatives per stage (24/48/96/192), each with a select register before
optimization; snapshot replay remains two T-to-one selections plus entry select,
independent of G. Row tags and four-entry refill metadata also remain per stage.

C affects only the Conv1 depth-one arrays: 768 declared data bits at G32 and
1,536 at G64. It leaves Conv2 padding unchanged. B1 changes total array counts
to 16/32/64/128 without changing the data bits in this table. The B16/B8 example
would use 72 arrays and 13,056 padded bits at G>=16, compared with G64's 384
arrays / 50,688 bits: **312 fewer declared arrays and 37,632 fewer declared data
bits**. This is a source estimate, not mapped LUTRAM/FF reduction; it trades
refill width unless implemented with wider writes or response serialization.

### Global fabric and direct-stage dispatch structures

| G | Activation arrays (two buffers) | Read port-slot candidates | Candidate register bits, PIPELINING=1 | Pending broadcast-mask bits | Five dispatcher metadata Queues: declared data bits |
|---|---:|---:|---:|---:|---:|
| 8 | 16 | 32 | 772 | 64 | 2,560 |
| 16 | 32 | 64 | 2,052 | 256 | 10,240 |
| 32 | 64 | 128 | 6,148 | 1,024 | 40,960 |
| 64 | 128 | 256 | 20,484 | 4,096 | 163,840 |

Global scalar arrays retain exactly `2*25088*8 = 401408` data bits before RAM
mapping; bank depth is 3136/1568/784/392. Every physical read port sees up to G
packet entries and chooses among four slots. Write selection sees G entries at
the head packet. Source read eligibility has `4G^2` lane tests; the disabled
slot-mask expression expands to `4G^3` duplicate-reduction terms (2,048 through
1,048,576 across this table). Write-ready conflict checks have
`4*G*(G-1)/2` pair tests: 112/480/1,984/8,064. Sharing, constants and lowering mean
these are **not physical comparator/LUT counts**.

Enabled candidate bits = `4G*(1+15+G)+4`, including prepared bits; RAM pending
broadcast masks add G^2 separately. Read requests, needed/arrived masks, assembled
results, write requests and remaining masks are additional shared state, not
included in that candidate figure. Local lane pruning does not eliminate it.
[Pipeline selection:20](../src/main/scala/config/MemoryPipelining.scala#L20)
uses global bank/slot geometry. Local B/C changes do not justify changing that
selection or its reservation/response lifetime.

There are five direct dispatchers (two pools, two Linears, one Softmax), each
with G operand FIFOs of depth eight and G four-bit credit counters. Operand data
plus traversal metadata is 12 bits per entry. Metadata has 4G bits per transaction
and depth 2G here: five dispatchers declare `40G^2` metadata bits, as tabulated.
Scalar Softmax's compute width one does not currently narrow its dispatcher.
Potential logical-requester counts are `3G+min(G,10)+1` across those five stages,
versus 5G now: 33/59/107/203 versus 40/80/160/320 operand FIFOs. At G64 this can
omit 117 depth-eight FIFOs (11,232 source data/metadata bits), plus corresponding
credits and metadata columns, **if** the dispatcher is separately generalized.
A core-only pruning patch does not automatically do so. Much of the inactive
state can already be synthesized away; the declared metadata bit count is not
163,840 mapped FFs.

### What existing synthesis does and does not establish

The routed P16 enabled build has 47,945 LUTs, 22,554 FFs, 165 BRAM tiles and
280 DSPs. Its Linear2 stage maps to **40 DSPs and ten RAMB18s**, consistent with
ten useful lane chains; each active FC1 lane in that hierarchy uses four DSPs
including its arithmetic/tail. It is not legitimate to subtract six more full
lane DSP allocations from that mapped design simply because Scala creates 16
Linear2 cores. Hierarchy flattening can also remove lane boundaries without
removing all shared control. No exact pre/post-pruning physical saving was run.
There is no completed P32/P64 utilization for the proposed comparisons.

## 9. Performance implications

Existing saved-reference results, **not new tests for this proposal**:

| G | PIPELINING=1 execution cycles | Conv1 | Pool1 | Conv2 | Pool2 | Linear1 | Linear2 | Softmax |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 16 | 305,714 | 25,130 | 2,308 | 226,182 | 1,190 | 50,205 | 271 | 421 |
| 32 | 153,538 | 12,584 | 1,188 | 113,286 | 672 | 25,109 | 271 | 421 |
| 64 | 79,915 | 8,089 | 670 | 57,588 | 308 | 12,561 | 271 | 421 |

Seven controller transition clocks account for stage sums. These are internal
execution clocks, excluding loading/final output drain, and are unrelated to
unverified routed Fmax. P64 disabled cycles remain unavailable.

A should preserve these results in principle **only if** active work identity,
MAC/parameter latency, packet/refill width, queue depth and response policy stay
unchanged. Removing inactive recipients from an acceptance AND, empty producers
from a mask, and permanently idle cores from a drain reduction preserves their
logical neutral values. This is structural reasoning, not formal equivalence or
a measured optimized run. Changing the current Conv constructor from G64 to 32
would also narrow refill and result packing, so its cycles cannot be asserted
to remain 8,089. The observed G32/G64 Conv1 cycles differ even though both have
32 active MACs: active MAC count alone is not a complete performance model.

Current row-refill packet counts, derived from the loader and corroborated by
unchanged physical-value counts, are:

| G | Conv1 `28*ceil(28/R)` | Conv2 `14*32*ceil(14/R)` | With R16/R8 example |
|---|---:|---:|---|
| 8 | 112 | 896 | Use current R8/R8 |
| 16 | 56 | 448 | 56 / 896 |
| 32 | 28 | 448 | 56 / 896 |
| 64 | 28 | 448 | 56 / 896 |

For G>=32, narrowing to R16/R8 introduces **476 additional refill transactions**,
not necessarily 476 additional inference cycles. Data values read remain 784 and
6,272. Global conflict resolution, preparation overlap, queue stalls and producer
ownership determine exposed latency. Holding R=G but serializing local writes
instead keeps external request count while increasing local refill service time.
B1 and C can retain both current packet count and local write rate.

Snapshot preparation accepts one tap per clock and captures the final response
one edge later: T+1 clocks for the request/capture phase. Ready/free-entry state,
row checks/refills and MAC stalls can add further time. Replaying one channel
group takes at least T accepted operand clocks. Conv2 G64 has one 288-tap channel
group, near this preparation bound; slower refill may become exposed. At lower
G there are more replay groups and more potential overlap, but no guarantee all
extra refill work is hidden. More row-cache read banks do not accelerate today's
one-tap producer, and fewer MACs below the nonempty-work bound can add replay
passes. Reduced local selection/control might improve timing with no added
register cycle, but no actual timing path validates that prediction here.

Active lanes need their dedicated parameter read bandwidth and scalar queues.
Conv's activation demand is one common tap, not C different taps. Pooling demand
is independent window taps and Linear repeatedly broadcasts equal features when
lanes stay aligned; neither inherits Conv's local-cache bandwidth argument.
Keep global G for those stages and preserve worst-case bank-conflict service,
not merely the average read rates of the saved vector.

## 10. Recommended architectural separation

| Quantity | Meaning / initial policy |
|---|---|
| Requested parallelism G | Existing user maximum; remains the model tensor packet and global activation transaction width. Positive power-of-two constraint and board interface remain unchanged. |
| Effective compute C | Static nonempty lane IDs for the stage head, inherited by its fused tail. May be non-power-of-two or one without changing global executor type. |
| Assignment stride S | Initially keep original G-based work IDs/parameter partitioning. Explicitly separate this from the number of instantiated chains; later rescheduling requires its own proof. |
| Local refill width R | Values the Conv loader can reserve/accept/store per transaction; initially G. A lower count is a bandwidth policy, not a consequence of C. |
| Local bank organization B | Column banks, word width, slot-folded depth and read/write ports; memory-owned implementation derived from geometry and required R. Snapshot count/T remain separate. |
| Global memory parallelism | Initially G scalar banks per buffer (or existing optional G/2 dual-port mode), same capacity/layout, four reservations and existing PIPELINING selection. |

Keep semantic `SchedulingPlan` and tensor layouts independent of physical lane
counts. A small **elaboration-time stage resource description** in `generator/`
can derive nonempty work IDs, assignment stride, refill width and cache geometry
from the existing StagePlan and G. Pass explicit compute identities to stage
construction and explicit cache geometry to control/memory; do not overload the
reserved `Window.parallelism` field. Memory owns storage implementation, control
owns traversal/ownership, and generator owns replication/adapters. No new runtime
mode, user flag, secondary tensor format or local general-purpose arbitration
fabric is necessary.

Start with existing geometry and derive C only. Stage connections still expose
G-wide packets, zero-filling omitted requester/result positions and forwarding
response positions/tags unchanged. Once separately generalized, dispatcher
logical N can differ from wire G. Result `last` must still mean the one final
packet whose accepted enables reach the full output count; expected element
count never shrinks to C. Global completion must still wait for every accepted
read response, local buffer and physically committed destination write.

D is useful as this separation of static responsibilities. Implementing a
universal adaptive bank-search/queue/port-conversion framework before measuring
B would add complexity without evidence.

## 11. Minimal incremental implementation plan

These are proposed follow-up changes, **not performed in this investigation**.

1. **C in isolation:** specialize `depth==1` inside local `ConvWindowStorage`.
   Preserve unreset pixel data, masked write enable, explicit one-edge enabled
   read response, returned qualification and snapshot alignment. Do not broaden
   it to all activation/parameter memories without evidence. Small inference
   tests establish synthesis compatibility; do not claim mapped area reduction.
2. **A in isolation:** derive nonempty work IDs for buffered Conv and direct
   stages. Omit their complete scalar-chain/result owners; retain original S/G
   assignment and all existing per-live-lane and tensor-wide assertions. Keep
   refill/cache organization fixed so this is not also a memory-bandwidth change.
   Conv C=1 and non-power-of-two compute sets must work inside banked execution.
3. **Remove demonstrated elaboration duplication:** compute Linear partitions
   once per stage rather than once per core, preserving each lane's exact HEX
   contents and emitted memory geometry. Compare identities and RTL; this is
   independent of changing global memory pipelining. Consider narrowing logical
   dispatcher state only as a separate patch with constant global packet format.
4. **B1 experiment:** fold row slots into cache address at R=B=G. Keep current
   tags/producer and read latency, compare inferred storage and local selection
   before considering any smaller R. This avoids adding a response-split queue.
5. **B2 / D only if measured benefit warrants it:** select B/R automatically from
   geometry, port demand, estimated padding and refill budget. Treat wider words
   or serialization as distinct tested access patterns, not hidden heuristics.
   Publish derived geometry through existing elaboration diagnostics/identity;
   retain only public PARALLELISM and PIPELINING controls.

## 12. Required functional, synthesis and timing verification

No tests or builds were run here because this report makes no hardware change.
A future implementation needs the following evidence before adoption:

| Check | Required behavior / existing test locations |
|---|---|
| Pure planning / structure | Compute counts equal nonempty schedule assignments for Conv, Linear, pooling, standalone element-wise, materialized views and scalar Softmax. Cover G8/16/32/64, one/non-power-of-two work counts, fused/unchained paths. Retain two global buffers and intended G banks; inspect instance hierarchy rather than only module definitions ([SchedulingPlanSpec](../src/test/scala/generator/SchedulingPlanSpec.scala), [ParallelExecutionSpec:324](../src/test/scala/generator/ParallelExecutionSpec.scala#L324)). |
| Local memory equivalence | Depth1/2 and larger, K1/3, widths below/equal/above R/B, input channels1/32, row/channel wrap, byte masks, padding, enabled one-edge reads, exclusive refill/read phases and canceled responses. Compare snapshot tap order/value, not just final output. |
| Ownership / backpressure | Two entries full, aligned release/final capture, producer overlap, independently stalled MAC recipients, slow global responses, blocked result writes, reset before/after issue/capture/publication and while response slices remain. Keep snapshot immutability and last-local-write row publication ([ParallelConvSpec:113](../src/test/scala/generator/ParallelConvSpec.scala#L113), [overlap tests:264](../src/test/scala/generator/ParallelConvSpec.scala#L264)). |
| Stage/address correctness | C_out and outFeatures smaller than G (including 1,10,32 under G64), partial final groups, pooling with fewer output elements than G, channel-spaced views and tails. Preserve original logical destinations, lane-local last, aggregate last, unique commits and drain. Verify no omitted lane can receive work ([ParallelLinearSpec](../src/test/scala/generator/ParallelLinearSpec.scala), [LaneTraversal](../src/main/scala/control/LaneTraversal.scala)). |
| Global protocol | Sparse request positions, duplicates/broadcasts, conflicts, padding-only packets, response stalls, queue recycling, both PIPELINING settings and existing dual-port mode. Fixed G mapping and metadata alignment survive local N changes ([BankedActivationMemorySpec](../src/test/scala/memory/BankedActivationMemorySpec.scala), [BankedReadDispatcherSpec](../src/test/scala/generator/BankedReadDispatcherSpec.scala)). |
| Saved models / cycles | Strict unchanged manifests, all exact outputs, masks and last; no regenerated expectations. Include P1/2/4 regression and target P8/16/32/64 where artifacts fit. For A/C require the recorded stage and total cycles to remain unchanged before asserting preservation; B requires measured refill, stage stalls and cycles instead of an assumed zero cost. |
| Synthesis mapping | Production `sbt compile`, focused existing suites, then isolated standard synthesis. Confirm both original synthesis blockers disappear without suppressing assertions, and inspect cache RAM/FF/LUTRAM and idle-chain optimization in hierarchical utilization. Record tool peak/aggregate memory separately from FPGA area. No resource/fit guarantee follows from successful elaboration. |
| Physical timing | Only after synthesis succeeds, standard Mini xc7a200tfbv484-2 50-to-100 MHz build with identical constraints/directives, no extra post-route optimization. Report routed setup/hold/pulse width, critical path logic/routing split, congestion/routes, DRC/CDC/methodology and unconstrained endpoints. Do not substitute placed/synthesis estimates or claim board validation from simulation. |

## 13. Decision

Proceed first with **C plus narrowly scoped A**, each independently verified.
They address distinct demonstrated synthesis blockers while retaining the shared
memory protocol and the best chance of preserving measured cycles. Next assess
row-slot folding and host partition reuse; defer narrower refill banking until
its bandwidth/area trade-off is measured. The general architecture should separate
G, C/S and R/B, but does not need a new global memory architecture merely to
avoid allocating work to empty operator lanes.
