# BankedReadDispatcher — architectural evidence for Section 2.9.2

**Inspected source revision:** `f51b7f64274cbcdfb93f9aede3d726eb1989ebfa`. Inspection began at its parent `ec1c3233df52fb5976ab1a5e177db047a56d09c8` with pre-existing staged changes to the executor, its residual test and the stage-execution follow-up. Those changes were committed during the investigation. The cited working-tree sources were checked against the resulting commit, and the dispatcher is identical in both revisions. The cycle examples are deductions from source. The verification section distinguishes test definitions from recorded runs.

## A. Architectural overview

**Placement.** The production instance is per **direct banked stage**, shared by its scalar lanes. The executor constructs one stage per plan entry with `readReservations = fabric.slots`. The stage wrapper selects `BufferedConvStage` for `parallelism > 1 && plan.head.node.isInstanceOf[ConvNode]`, otherwise `DirectBankedStageScheduler`. Only the latter instantiates `new BankedReadDispatcher(capacity, parallelism, width, readReservations, withSkip = plan.readSkip)`. Configured P=1 takes the separate `MemoryHandler` path. The banked executor's final output gather also has its own traversal and metadata queue. [ModelExecutor.scala 14–23, 191–195][model] · [BankedModelExecutor.scala 168–189][stages] · [final gather 318–330, 340–355][gather] · [BankedStageScheduler.scala 58–82][direct] · [stage selection 245–271][select]

| Path | Producer → dispatcher → destination |
|---|---|
| Traversal and feedback | For parallel direct stages, one `LaneTraversal` per instantiated scalar chain supplies a single-lane descriptor. Its `advance` comes from the dispatcher's capture of that lane. The banked scalar fallback uses position 0 and a scalar traversal selected by access pattern (`SequentialTraversal`, or `WindowControl` for the window branch). The scheduler masks pre-start requests and fences a wrapping fallback descriptor after its final reservation. [BankedStageScheduler.scala 11–35][lanes] [162–197][trav] |
| Primary read | Packed request → stage read port → selected running stage's activation fabric → read engine. Response takes the reverse route. The engine owns bank selection, physical issue, assembly and ordered delivery. The dispatcher owns reservation, packing and the correspondence between a response position and a scalar stream. [BankedStageScheduler.scala 68–76][direct] [BankedModelExecutor.scala 200–202, 245–248][route] [BankedActivationMemory.scala 26–45, 67–72][fabric] [BankedReadEngine.scala 64–95, 306–330][engine] |
| Operand and feedback | Position ℓ of a returned vector → FIFO ℓ → `core.io.in` of scalar `StageScheduler` ℓ. The core gates ready with its active state and connects it to the head operator. Successive fused operators receive streams from their predecessors. The scheduler owns start, lane work, result addressing and writes. It connects core output readiness to a result queue, so downstream pressure can eventually reach the dispatcher through the core. [BankedStageScheduler.scala 114–142][core] [199–211, 217–241][result] [StageScheduler.scala 39–89][scalar] |
| Residual read | For an Add stage the plan supplies `readSkip` and the saved tensor layout. A second `LaneTraversal` per active lane uses that layout and the same start/advance as its primary partner. It contributes only the second address. The optional skip port connects through the running stage to a separate single-buffer banked memory. A paired FIFO entry supplies the primary stream and the `skipData` sideband to the same `QuantizedAdd` input handshake. Saving a producer's output to skip storage is a write-side operation. [SchedulingPlan.scala 215–225][plan] [BankedStageScheduler.scala 142–152][skiptrav] [BankedModelExecutor.scala 52–61][mems] [203–223][route] [StageScheduler.scala 56–71][scalar] |
| Buffered convolution | `io.read <> windows.io.read` and `windows.io.response <> io.response` connect the banked port directly to `BufferedConvControl`. Snapshot/replay supplies the computational lanes. The direct scheduler contains a conditional `ConvParameterDelivery` connection, but the normal banked Conv selection takes the buffered branch before that scheduler is instantiated. [BufferedConvStage.scala 35–49][buffered] [BankedStageScheduler.scala 125–141][core] [257–268][select] |

**Configuration boundary.** The dispatcher sees the configured packet width P even when fewer scalar lanes are instantiated. The scheduler defaults descriptors to zero, ties unused operand ports' ready low, and overrides only instantiated positions. A permanently unused position therefore never reserves credit. A temporarily credit-limited lane keeps its current traversal position for a later packet. P changes vector widths, number of logical FIFOs/counters and potentially metadata depth. Single/dual-port selection changes the fabric's bank count (P or P/2). Pipelining can change the fabric admission edge and response latency and can register operands inside Add. Neither option is a dispatcher parameter. Only `withSkip` elaborates the second address, ports, sent bits and paired FIFO payload. These are source-level structures, without a claim about their post-synthesis resource count. [BankedStageScheduler.scala 21–35][lanes] [62–82][direct] [BankedReadDispatcher.scala 25–55, 61–85][d] [BankedActivationMemory.scala 26–45][fabric] [BankedReadEngine.scala 73–95][engine] [QuantizedAdd.scala 14–28][add]

## B. Internal state and buffering

Let P be configured lanes, W the dispatcher's data width, A = max(1, ceil(log₂(capacity))) address bits, D the operand depth, and R the fabric read reservations. A queue counts entries, irrespective of how many lane positions are active. Widths below describe logical payloads and exclude the queue implementation's pointers and control. [BankedActivationIO.scala 11–22][io] [Interfaces.scala 29–36, 161–164][packet] [BankedReadDispatcher.scala 25–77][d]

| Register or queue | Stored information | Capacity or width | Purpose | Allocate or set | Release or clear |
|---|---|---|---|---|---|
| `requests` | Banked packet (P addresses, enables, valid bits, padding words, 8-bit tag), four P-bit metadata masks, optionally P skip addresses | 2 packets, `pipe = false, flow = false` | Snapshot traversal independently of fabric ready, retain a stable head across stalls | `requests.io.enq.fire` | `requests.io.deq.fire` at primary acceptance or completion of both accepts |
| `metadata` | `active, first, end, last`, each P bits | M entries, 4P bits each, `pipe = false, flow = false` | Associate each issued logical transaction with its ordered return | `requests.io.deq.fire` | `io.response.fire`, jointly with skip when present |
| `credit(l)` | Number of reserved, unconsumed scalar operands for lane ℓ | P counters, each ceil(log₂(D+1)) bits, range 0…D | Reserve downstream space before advancing traversal | `io.advance(l)` | `io.operands(l).fire`. Simultaneous events leave count unchanged |
| `queues(l)` | One scalar traversal packet (W-bit data, laneValid, first, endGroup, last), optionally one signed W-bit skip value | P independent FIFOs, D entries each | Retain ordered data and flags, including both Add operands under a common valid | `io.response.fire && metadata.io.deq.bits.active(l)` | That lane's operand handshake |
| `primarySent`, `skipSent` | Whether each fabric already owns this request head | Two one-bit registers, only with skip | Suppress duplicate issue while the other destination waits | Respective request port fires | Both cleared on head dequeue with priority over set |

The initial credit and sent bits are zero. Reset clears queue occupancy and cancels outstanding dispatcher work. The fabric and its controller must share a coherent reset/cancellation boundary for subsequent responses to belong to the new stream. `reserved` exposes the credit vector and `busy` is combinational. Neither allocates further state. [BankedReadDispatcher.scala 40–97, 136–159][d] [BankedReadDispatcherSpec.scala 128–181][requesttest] [BankedSkipDispatcherSpec.scala 75–86][skiptest]

**Elaboration.** D defaults to 8. Production sets the primary and optional skip fabrics to four slots each and passes the primary's `slots` as R. Standalone fabric instantiations with `queueDepth == 0` derive `max(4, 2 * parallelism)` slots. The dispatcher computes:

```scala
// metadataDepth(readReservations), lines 13–16
1 << log2Ceil(readReservations + 1)
// instance, lines 61–63
val metadataDepth = math.min(math.max(4, 2 * lanes),
  BankedReadDispatcher.metadataDepth(readReservations))
```

The helper gives the smallest power of two **strictly greater** than R, with a guard of 0 < R < 2³⁰. The minimum preserves a smaller lane-based queue. At production R=4, M=4 for P=2 and M=8 for P≥4. A unit-test P=1 dispatcher also gives M=4 at R=4. Thus four fully issued packets can fill metadata at P=2. At P=4 the four fabric slots fill first, leaving metadata enqueue-ready on the retirement edge. A smaller M than R in a custom instance would itself limit issue. At most min(M,R) fully issued packets await response, up to two further packets can be packed, and each participating lane is independently bounded by D across all phases. These maxima need not be reachable simultaneously. [BankedReadDispatcher.scala 9–26, 52–71][d] [BankedModelExecutor.scala 52–61][mems] [185–188][stages] [BankedActivationMemory.scala 26–35][fabric] [BankedMetadataCapacitySpec.scala 61–103][captest]

## C. Admission, reservation and return

**Capture from traversal.** These are the dispatcher expressions at lines 99–112 and 137. The source copies address, padding and flags even for an unselected position. Only the active mask gives that position meaning. [BankedReadDispatcher.scala 99–113, 136–145][capture]

```scala
val eligible = VecInit((0 until lanes).map(l => io.requests(l).laneValid(0) && credit(l) < depth.U))
requests.io.enq.valid := eligible.asUInt.orR && !reset.asBool
val reserve = requests.io.enq.fire
// inside the per-lane connections
requests.io.enq.bits.packet.enable(l) := eligible(l) && io.requests(l).enable(0)
requests.io.enq.bits.packet.laneValid(l) := eligible(l)
io.advance(l) := reserve && eligible(l)
```

A capture requires at least one eligible lane, reset deasserted and space in the two-entry request queue. All currently eligible positions share **one logical packet**. No common address or alignment of traversal flags is required. With one queue entry occupied, capture and issue may coincide. When full, this queue only reopens on the clock after a dequeue. An individual traversal sees no advance while its descriptor is excluded or the queue cannot capture. Sequential traversals compute storage addresses and boundaries locally. For example, MaxPool supplies `enable(0) := busy && inside` and the minimum signed padding value while the lane remains valid. Such a tap consumes a credit and receives a FIFO entry. The engine initializes disabled valid lanes from `req.padding(lane)` and marks them complete without a physical read. An entirely padding packet still issues logically. An inactive position receives no FIFO entry. [LaneTraversal.scala 15–56, 71–98, 121–132][controller] [BankedReadEngine.scala 324–331][padding] [BankedReadDispatcherSpec.scala 148–163][requesttest]

**Issue to memory.** For an ordinary read, the following second admission boundary transfers the head and its descriptor together. A captured traversal can already have advanced several clocks before this edge. [BankedReadDispatcher.scala 78, 92–98][issue]

```scala
val requestAvailable = requests.io.deq.valid && metadata.io.enq.ready && !reset.asBool
io.read.valid := requestAvailable
requests.io.deq.ready := io.read.ready && metadata.io.enq.ready && !reset.asBool
metadata.io.enq.valid := requests.io.deq.fire
metadata.io.enq.bits := requests.io.deq.bits.metadata
```

The selected executor gates stage read-ready with `running && fabric.io.read.ready`. The engine computes `io.read.ready := running && io.acceptEnabled && readSpace`, where registered admission uses `readCount < slots.U` and the other case uses `readCount < slots.U || io.response.fire`. The activation fabric supplies `reads.io.acceptEnabled := sourceFull && (!active || (!loading && !writes.io.finalQueued))`. The current source must be available, and during an active fill the fabric accepts reads only for a non-load fill whose final write has yet to queue. A full, non-pipelined metadata FIFO independently prevents a new issue on its own first retirement edge. A head held at issue eventually fills the packing queue if traversals keep offering work. [BankedModelExecutor.scala 200–202][route] [BankedReadEngine.scala 92–95][engine] [BankedActivationMemory.scala 67–84][fabric] [BankedMetadataCapacitySpec.scala 71–97][captest]

**Ordered return.** The dispatcher assigns `packet.tag := 0.U`. The engine allocates at `readTail`, delivers the completed `readHead` (or its registered delivery), and advances the head on external response acceptance. Those guarantees associate response number n with metadata entry n. Equal addresses, identical masks or different traversal flags require no search. The dispatcher checks the primary tag and the returned mask against the descriptor. For an ordinary read, `io.response.ready` is true throughout normal operation, including when every scalar stalls. The response handshake removes one metadata entry and enqueues all its active lanes on the same edge. An operand FIFO exposes its head until its own consumer accepts it. This preserves FIFO order **within** a lane. Lanes may retire their corresponding operands on different clocks. [BankedReadEngine.scala 64–95][engine] [320–323, 349–364][padding] [BankedReadDispatcher.scala 102, 118–155][return]

**Reservation invariant.** In a reset-free interval, for lane ℓ define Qℓ as the number of packed request entries with that position active, Mℓ as the number of issued metadata entries with it active and Fℓ as its operand FIFO occupancy. A partially issued Add head belongs entirely to Qℓ. Counting entries immediately after each clock gives

```text
credit(ℓ) = advances(ℓ) − operand handshakes(ℓ) = Qℓ + Mℓ + Fℓ ≤ D.
```

All counts start at zero. Capture increments Qℓ and credit together. Issue transfers one from Qℓ to Mℓ. Response acceptance transfers one from Mℓ to Fℓ. Lane acceptance decrements Fℓ and credit. These changes add independently when events coincide. The source updates credit only `when(io.advance(l) =/= io.operands(l).fire)`, using `Mux(io.advance(l), credit(l) + 1.U, credit(l) - 1.U)`. Capture tests the old count against D, so a lane at D cannot reserve on the edge that first frees a credit. On an active return, Mℓ ≥ 1 before the edge, hence Fℓ ≤ D−1 even if the consumer is stalled. This proves enqueue space without a response-ready path through the scalar cores. The implementation asserts queue readiness for active returns, the credit upper bound, and nonzero credit on consumption. [BankedReadDispatcher.scala 97–111][capture] [114–155][return]

**Backpressure.** One stalled FIFO head retains its payload. Further issued responses for that lane fill its reserved entries. Once the lane reaches D reservations, later packets omit it and its traversal waits. The same rule applies independently to several stalled lanes. Remaining eligible lanes can advance and consume in their own order, subject to shared packing space, metadata space and fabric progress. A blocked shared request head or an early residual response can delay later transactions for every lane. Packed requests remain in `requests`, issued descriptors in `metadata`, and completed operands in the respective lane FIFOs. New capture stops exactly when reset is asserted, the packing queue is full, or no lane is eligible. Progress requires the relevant destinations eventually to accept. Safety of retention requires no particular stall duration. [BankedReadDispatcher.scala 52–55, 78–101][issue] [118–159][return] [BankedStageScheduler.scala 195–205][result]

### Residual synchronization

**Requests.** Both port payloads come from the same head. The skip packet copies the primary mask, enables, padding and tag and replaces only the address vector. The per-fabric acceptance bits survive stalls. They reset for the next head only after both destinations have taken this one. Metadata capacity is checked before either half is offered. While a head is partially sent, no other head can take that metadata space. [BankedReadDispatcher.scala 78–98][issue]

```scala
io.read.valid := requestAvailable && !primarySent
skipRead.get.valid := requestAvailable && !skipSent
requests.io.deq.ready := requestAvailable && (primarySent || io.read.fire) && (skipSent || skipRead.get.fire)
```

A first acceptance allocates one slot in that fabric. It releases neither the packed head nor its lane credits. Completion of the second acceptance, including simultaneous acceptance, dequeues the head and enqueues exactly one descriptor. During normal operation a fabric’s outstanding count is the metadata occupancy plus one if that fabric alone has accepted the current packed head. Both halves can never stay marked sent after an edge because head dequeue clears the flags. Each fabric therefore sees the same sequence of logical packets once, even though its acceptance clocks can differ. The accepted half may already be presenting a response before the second half issues. It remains at the fabric output until the pair can retire. [BankedReadDispatcher.scala 78–98, 118–126][issue] [BankedActivationMemory.scala 187–192][stable]

**Responses.** In the skip configuration the source reduces to the following conditions. [BankedReadDispatcher.scala 118–149][return]

```scala
// io.response.ready, withSkip branch
!reset.asBool && metadata.io.deq.valid && skipResponse.get.valid
// skip response.ready
!reset.asBool && metadata.io.deq.valid && io.response.valid
// metadata dequeue
metadata.io.deq.ready := io.response.fire
```

Thus both fires are the same Boolean: out of reset, metadata present and both response heads valid. The earlier **arrival** waits in its own fabric. There is no dispatcher register for an unpaired response. On joint acceptance both fabrics retire their head reservations, the dispatcher pops one descriptor, checks matching lane masks, and stores both values at each active lane. The skip value follows the same FIFO head and has no separate consumer-ready signal. A stalled Add retains both values together. The lane credit is released on that lane's input acceptance, even if a pipelined Add still owns the pair internally. [BankedReadEngine.scala 73–95][engine] [320–323][padding] [BankedReadDispatcher.scala 118–154][return] [StageScheduler.scala 56–71][scalar] [QuantizedAdd.scala 14–28][add]

### Completion and drainage

```scala
io.busy := requests.io.deq.valid || metadata.io.deq.valid || credit.asUInt.orR
```

An empty request queue means all **captured** requests have issued to every required destination. To conclude that the stage has issued its final request also requires exhausted traversals or the fallback's end fence. An empty metadata queue means every **fully issued** transaction has returned to the dispatcher. It does not account for a partially issued Add head, which the request queue still holds. Zero credits means every reserved operand has been accepted by its lane. Under the invariant this includes all operand FIFOs, so `busy` needs no separate FIFO-occupancy or sent-bit term. An idle dispatcher before first capture, or between requests, cannot establish stage completion. [BankedReadDispatcher.scala 78–98][issue] [136–159][return] [LaneTraversal.scala 34–56, 98–111][controller] [BankedStageScheduler.scala 188–197][trav]

The direct stage requires `packed === plan.output.elements.U && !packetValid && !dispatcher.io.busy && !cores.map(_.io.control.busy).reduce(_ || _) && !mask.asUInt.orR`, with `mask` reflecting pending result heads. A lane can have consumed its last operand while its core still owes a result. The executor checks `assert(selectedDrained, "Physical stage completion before scalar lane drain")` at the physical completion event. Dispatcher idle contributes one term to that invariant. [BankedStageScheduler.scala 215–241][result] [StageScheduler.scala 39–46][scalar] [BankedModelExecutor.scala 245–254][route] [309–315][finish] [BankedActivationMemory.scala 159–166][commit]

## D. Representative transaction sequences

**Source-derived examples, not simulation traces.** C0, C1, … denote rising edges on which the listed transfers occur. Request, metadata and operand queues have no empty bypass. Response presentation times below are chosen to illustrate the interface and imply no fixed RAM latency. Assume reset deasserted, an active stage, legal ordered responses and no unmentioned transactions. [BankedReadDispatcher.scala 52–101][issue] [118–155][return] [BankedActivationIO.scala 7–22][io]

| Case | Edges and ownership changes |
|---|---|
| 1. Ordinary read | C0 captures A with lanes 0 and 1 active. Both traversals advance and each credit becomes 1. C1 accepts A at memory and enqueues its metadata. Suppose A returns at C4. Both operand FIFOs enqueue at C4 and metadata retires. C5 both lanes consume, returning both credits to zero. |
| 2. Multiple outstanding | C0 captures A. C1 issues A and captures B. C2 issues B, before A returns. For a lane in both packets, credit is 2 and metadata holds [A,B]. C5 returns A. C6 returns B while the lane consumes A. C7 consumes B. Metadata occupancy after C5/C6 is 1/0, while lane credit after C5/C6 is 2/1. |
| 3. Independent stalls | Use a valid small instance D=2, with both lanes in A and B. C0 captures A, C1 issues A and captures B, C2 issues B. Both credits are now full. C4 returns A. C5 returns B while lane 1 consumes A and lane 0 stalls. C6 lane 1 consumes B and can reserve its next tap C. The packet mask contains only lane 1. Lane 0 keeps A at its FIFO head and B behind it. If lane 0 takes A at C8, its next tap becomes eligible at C9. |
| 4. Split Add request | C0 captures X and reserves one credit per active lane. C1 primary accepts, skip stalls. After C1 the head still holds X and only `primarySent` is set. C2 primary valid is low and skip continues presenting X. C3 skip accepts. The head leaves, both sent bits clear and X's single metadata entry becomes visible next cycle. The same sequence works with the destinations reversed. |
| 5. Split Add response | Assume both requests for X have issued and its descriptor is at the head. C5 primary presents X while skip is absent. Primary ready is low. C6 primary still holds X. C7 skip presents X. Both responses fire, both fabric slots retire, metadata pops and each active FIFO captures its pair. At C8 lane 1 may consume its pair while lane 0 stalls until C11. Lane 0 releases its credit at C11. |

## E. Verification evidence and limits

The following counts come from existing local JUnit XML reports in `target/test-reports/`. No simulation was run for this investigation. These reports establish historical executions of named cases. They carry no verified Git revision for the inspected tree.

| Existing evidence | Property exercised | Recorded result |
|---|---|---|
| [BankedReadDispatcherSpec.scala 45–119][dtest] | Ordered delayed mock responses, padding, boundaries, credit saturation, independently held lane, simultaneous issue/return, final counts and idle | [Suite XML][dxml], 10/10 passed in total, including the next two families |
| [Same suite 128–181][requesttest] | Two captures with memory blocked, full-queue recovery, concurrent enqueue/dequeue, reset cancellation and a clean replacement | Three of those ten cases, P=2/4/8 |
| [Same suite 187–235][broadcasttest] | Real-fabric broadcast into differently stalled lanes, checked values and boundaries, drain | Three of those ten cases, P=2/4/8 |
| [BankedMetadataCapacitySpec.scala 58–103][captest] [134–208][capstress] | Depth helper, P=2 full-metadata bubble, saturation and refill with real fabric, padding/conflicts/broadcast, held payload and independent progress, reset and drain. Fabric cases (P,R) = (1,1), (4,4), (8,8), (32,4) | [Suite XML][mxml], 6/6 passed |
| [BankedSkipDispatcherSpec.scala 11–86][skiptest] | Independently throttled request destinations, asymmetric response delays, equal response fires, exact primary and skip values and flags under lane stalls, zero credits/idle, reset of a partially issued pair | [Suite XML][sxml], 2/2 passed, P=2/4 |
| [BankedActivationMemorySpec.scala 286–331, 435–489][ordertest] | Real engine order: compares the presented response against the expected request, including tag, sparse mask and data under response stalls | Source coverage. Dispatcher-only mock replies assume ordering |
| [BankedResidualSpec.scala 49–83, 189–258][residualtest] | Executor-level stage drain and read-idle at finish, paired Add arithmetic, partial groups, restart, single/dual-port and a separate pipelined P=16 case | [Available suite XML][rxml] records **four projection cases only**, P=2/4 × single/dual-port, all passed. It gives no result for the P=16 case |

**Verification gaps.** The focused tests sample schedules and check endpoints. Their scoreboards do not explicitly assert the full per-cycle decomposition Qℓ + Mℓ + Fℓ for every lane. The residual test counts split request edges in aggregate and checks paired outputs. It does not require separate coverage hits for primary-first and skip-first response *presentation*, or for reset after each possible first acceptance. The dispatcher checks the primary tag and the masks. An illegal permutation of equal-mask responses cannot be detected from constant tag zero. In-order delivery is an explicit fabric dependency exercised at the memory boundary. These are limits on evidence and observability. Inspection found no dispatcher correctness defect under the implemented fabric and traversal contracts. [BankedReadDispatcher.scala 118–155][return] [BankedReadDispatcherSpec.scala 70–119][dtest] [BankedSkipDispatcherSpec.scala 41–86][skiptest] [BankedReadEngine.scala 64–95][engine]

## F. Thesis subsection

[Ready-to-insert LaTeX subsection](banked-read-dispatcher.tex). The provided section numbers are used for cross-references because no thesis label definitions were available in the checkout. The subsection defines the requested label `sec:banked_read_dispatcher`.

## G. Content distribution

| Destination | Detail to place there |
|---|---|
| 2.9.2 — BankedReadDispatcher | Keep the three ownership events (capture, return, scalar acceptance), sparse packing, saved traversal boundaries, per-lane isolation, Add pairing and the dispatcher's idle condition. |
| 2.9.3 — Lane Assignment | Derive output identities, strides, traversal address sequences and the common advance of the two Add traversals. |
| 2.9.4 — Effective Parallelism | Explain which scalar instances elaborate, why logical lane indices are preserved and how permanent inactivity differs from temporary credit exhaustion. |
| 2.9.5 — Scalar Fallback | Explain why Softmax gets lane 0, traversal selection and the start/end fences. Distinguish banked fallback from the P=1 executor. |
| 2.10.2 — Outstanding Transactions | Give the quantitative bounds for packed requests, fully issued packets and per-lane reservations, plus metadata headroom and the full-queue refill edge. Refer back to 2.8.4.3 for engine slots. |
| 2.10.3 — Backpressure and Completion | Use the credit conservation proof, simultaneous reserve/consume case, shared head blocking and composition of dispatcher idle with scalar and write drainage. |
| 2.11 — Testing | Present test configuration, scoreboard, named cases, recorded results and verification gaps. |
| Appendix | Keep the state table, exact Boolean expressions, all five illustrative sequences and revision-specific line references as audit material. |

[model]: ../src/main/scala/generator/ModelExecutor.scala#L14
[stages]: ../src/main/scala/generator/BankedModelExecutor.scala#L168
[gather]: ../src/main/scala/generator/BankedModelExecutor.scala#L318
[route]: ../src/main/scala/generator/BankedModelExecutor.scala#L200
[mems]: ../src/main/scala/generator/BankedModelExecutor.scala#L52
[finish]: ../src/main/scala/generator/BankedModelExecutor.scala#L309
[direct]: ../src/main/scala/generator/BankedStageScheduler.scala#L58
[select]: ../src/main/scala/generator/BankedStageScheduler.scala#L245
[lanes]: ../src/main/scala/generator/BankedStageScheduler.scala#L11
[trav]: ../src/main/scala/generator/BankedStageScheduler.scala#L162
[core]: ../src/main/scala/generator/BankedStageScheduler.scala#L114
[result]: ../src/main/scala/generator/BankedStageScheduler.scala#L199
[skiptrav]: ../src/main/scala/generator/BankedStageScheduler.scala#L142
[scalar]: ../src/main/scala/generator/StageScheduler.scala#L39
[buffered]: ../src/main/scala/generator/BufferedConvStage.scala#L35
[plan]: ../src/main/scala/generator/SchedulingPlan.scala#L215
[d]: ../src/main/scala/generator/BankedReadDispatcher.scala#L25
[capture]: ../src/main/scala/generator/BankedReadDispatcher.scala#L99
[issue]: ../src/main/scala/generator/BankedReadDispatcher.scala#L78
[return]: ../src/main/scala/generator/BankedReadDispatcher.scala#L118
[controller]: ../src/main/scala/control/LaneTraversal.scala#L15
[fabric]: ../src/main/scala/memory/BankedActivationMemory.scala#L26
[stable]: ../src/main/scala/memory/BankedActivationMemory.scala#L187
[commit]: ../src/main/scala/memory/BankedActivationMemory.scala#L159
[engine]: ../src/main/scala/memory/BankedReadEngine.scala#L64
[padding]: ../src/main/scala/memory/BankedReadEngine.scala#L320
[io]: ../src/main/scala/memory/BankedActivationIO.scala#L7
[packet]: ../src/main/scala/interfaces/Interfaces.scala#L29
[add]: ../src/main/scala/operators/QuantizedAdd.scala#L14
[requesttest]: ../src/test/scala/generator/BankedReadDispatcherSpec.scala#L128
[dtest]: ../src/test/scala/generator/BankedReadDispatcherSpec.scala#L45
[broadcasttest]: ../src/test/scala/generator/BankedReadDispatcherSpec.scala#L187
[skiptest]: ../src/test/scala/generator/BankedSkipDispatcherSpec.scala#L11
[captest]: ../src/test/scala/generator/BankedMetadataCapacitySpec.scala#L58
[capstress]: ../src/test/scala/generator/BankedMetadataCapacitySpec.scala#L134
[ordertest]: ../src/test/scala/memory/BankedActivationMemorySpec.scala#L286
[residualtest]: ../src/test/scala/generator/BankedResidualSpec.scala#L49
[dxml]: ../target/test-reports/TEST-generator.BankedReadDispatcherSpec.xml
[mxml]: ../target/test-reports/TEST-generator.BankedMetadataCapacitySpec.xml
[sxml]: ../target/test-reports/TEST-generator.BankedSkipDispatcherSpec.xml
[rxml]: ../target/test-reports/TEST-model.BankedResidualSpec.xml
