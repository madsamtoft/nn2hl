# Banked activation-memory foundation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

`memory.BankedActivationMemory` is a standalone, variable-latency fabric. It is
now connected to the P>1 `BankedModelExecutor`; production P=1 execution still
uses the unchanged `MemoryHandler`/`TensorMemory` path. This document records the
foundation milestone. See [parallel scalar execution](parallel-scalar-execution.md)
for the subsequent lane integration and its verification. Scalar arithmetic
and parameter ROM implementations remain unchanged.

## Storage and interfaces

For logical capacity C, storage width W and power-of-two parallelism P, each
buffer instantiates P `ActivationBank` modules, each containing one enabled
`SyncReadMem`. There are exactly 2P bank instances, independent of queue depth.
Bank b owns addresses b, b+P, ... below C; its depth is zero when b >= C and
otherwise floor((C-1-b)/P)+1. Populated depths sum to C per buffer. Address
translation selects the low log2(P) bits and shifts away those bits; P=1 uses
bank zero and the unchanged address. Unsupported P fails elaboration.

An empty bank has one inaccessible dummy physical row because Chisel memories
need positive depth. This adds no logical capacity and synthesis may remove it.
No access may enable an empty bank or an address >= C. Enabled out-of-range
accesses assert; disabled lane addresses are ignored. Width and signed bit
patterns are preserved. RAM contents are not cleared on reset/restart.

Small/nonuniform partitions can waste BRAM granularity or infer distributed RAM.
The instance/row checks establish partitioned RTL storage, not a particular
number of mapped BRAM tiles. Bounded transaction/result registers are additional
protocol storage, not copies of the activation tensors.

`BankedActivationIO` exposes ready/valid `configure`, `read`, `response` and
`write` streams, plus ownership, queue-busy, enqueue/commit counts and a completion
pulse. Configuration supplies an output element count and selects initial load
of A or a stage fill of the buffer opposite the current source. Length is a
count, not the highest destination address: channel-spaced destinations remain
legal. Readers must only reference initialized tensor locations.

## Read scheduling contract

- Each accepted transaction contains P independently addressed lanes, an active
  mask, RAM-enable mask, per-lane padding and caller tag. Enable implies active.
  An active disabled lane returns padding; an inactive lane returns zero with
  its validity bit clear. Entirely inactive transactions are allowed.
- Acceptance reserves a complete response slot until consumption. There are Q
  slots, default max(4, 2P); explicitly configured Q must be a positive power of
  two. A retiring slot can accept a replacement on the same edge. No downstream
  readiness is required when issuing an already reserved physical read.
- Each bank independently selects the oldest accepted transaction with work for
  that bank, then the lowest pending lane. Equal addresses in that transaction
  share one physical read and broadcast to all matching lanes. Coalescing across
  separate transactions is deferred. A free bank can service a younger
  transaction while another bank serializes an older transaction.
- Bank reads retain one-clock RAM latency. Saved slot, lane mask and source
  selection align the return with its reservation. The fabric captures returned
  data in response registers; assembled transactions leave in acceptance order,
  with unchanged data, masks and tag while stalled. Tags need not be unique for
  internal correctness.
- With finite Q, each bank has at most QP distinct pending addresses. Oldest-first
  service prevents starvation regardless of continued input traffic. Physical
  service finishes within QP issue clocks plus pipeline capture; delivery also
  depends on older responses and consumer readiness. A consumer may stall
  indefinitely; this intentionally backpressures acceptance without losing data.

## Writes, completion and restart

Write packets contain up to P enabled data/address pairs and a tensor-final
`last`. At least one element must be enabled. Every enabled destination must be
unique across the configured fill. Within-packet duplicates assert; an additional
cross-packet history check exists only with verification instrumentation enabled.
There is no production capacity-sized duplicate-detection bitmap. Correct
traversal must guarantee uniqueness.

A separate Q-entry queue holds write packets. Only its oldest packet issues;
each bank commits its lowest remaining lane per clock. Different banks write in
parallel, while conflicts serialize. A packet retires on its final physical
write edge and may be replaced in the same clock. Enqueued counts accepted
elements; committed counts actual RAM write enables. Neither count measures
queue packets. A queued packet takes at most P issue clocks; consumer read stalls
do not stop its physical writes.

`last` must coincide with the configured element count. Accepting it fences new
writes and source-read requests; previously accepted reads still finish and must
be consumed. On the clock after all writes have committed and both queues have
drained, `completed` pulses and whole-buffer ownership changes. A held read
response therefore prevents early swapping even after the final write commits.
The caller must submit all required source reads no later than acceptance of its
final write packet.
Future executor integration must additionally require all scalar chains and
parameter transactions to drain before accepting this as stage completion.

Reset or `restart` cancels queued requests, in-flight response metadata, writes,
counters and ownership. It suppresses transfers and physical enables, but does
not erase RAM. The next use requires an initial load; canceled transactions have
no response or completion. A write already committed before cancellation remains
physically present but has no valid tensor ownership.

`BankedScalarReadAdapter` is an optional P=1 bridge for raw `TensorReadPort`
users. It prefetches while scalar ready is low, saves a banked response, then
accepts the scalar request and presents `dataValid` exactly one clock later.
The requester holds its request/address/enable until acceptance. `release` is
forwarded to the owner rather than canceling accepted transactions. Connect the
adapter's reset to the fabric reset/restart domain. This bridge adds request
wait time; leaving it outside the current executor preserves existing P=1 cycles.

## Verification and artifact provenance

Run `sbt -Dsimulator=verilator "testOnly memory.BankedActivationMemorySpec"`.
The suite covers P=1/2/4 with non-divisible C=17, spaced addresses, C<P, one-slot
queues, full conflicts, cross-transaction bank independence, duplicate broadcast,
inactive/padded lanes, partial writes, saturated queues, response stalls, final
commit/ownership fences, signed extremes and reset/restart with pending work.
Negative tests intentionally trigger assertions for invalid addresses, duplicate
writes and excessive configured lengths. Generated CHIRRTL/SystemVerilog checks
P=1/2/4/8/16 for exactly 2P banks, 2C populated rows, no runtime div/rem and no
verification history bitmap. P=8/16 protocol simulation remains future coverage.

The final Verilator run passed 61 tests in 14 fabric, memory, traversal and
chaining suites, including all 29 new fabric cases. CI discovery matches the
updated suite inventory; all six Python CI-infrastructure tests passed. The
17-element reversed-address fill, measured from first packet presentation through
the completion pulse (excluding configuration), took:

| P | Fill clocks | Activation bank instances | Rows per buffer |
| ---: | ---: | ---: | --- |
| 1 | 20 | 2 | 17 |
| 2 | 11 | 4 | 9, 8 |
| 4 | 7 | 8 | 5, 4, 4, 4 |

The mixed read stress completed all 80 transactions at each P, including forced
output stalls and queue saturation: 126/132/152 clocks and 61/102/179 physical
reads respectively. Those requests contain different enabled element counts,
so these are protocol progress measurements rather than a scaling benchmark.
The deliberately bank-conflicting fills observed 0/5/41 input stall clocks at
P=1/2/4 and subsequently drained correctly. Held final read responses prevented
ownership changes after all final writes had physically committed.

Evidence and reports are saved in `build/banked-activation/`. Current MNIST's
ONNX is SHA-256 `5db11bbba6d2cefc9f64f97cfc1fdb04fd106f97a967deb83fa01130fc54fb76`.
Re-extraction into `recovery/mnist_int8` reproduces all ten current extracted files
byte-for-byte (`recovery/identity.json`). Integer references were regenerated from
these exact files, seed 42, requantization/Softmax fractional precision 32/24;
their existing `reference.json` records artifact hashes and tool versions. No
training or substitution of old vectors was performed. Original ONNX and integer
reference output differ at one of ten elements by one; integer hardware
comparisons retain exact equality.

These artifacts differ from older saved reference manifests. The historical
4,701,797-cycle, 1,576-LUT/1,249-FF, 131-BRAM/19-DSP, +0.560-ns routed-WNS
MNIST identity cannot be reconstructed from the available matching files.
Current-model verification must not be presented as restoration of those exact
weights or as a comparable resource/timing measurement.

Current MNIST passed all 16 expanded node cases and its complete-model case with
one matching vector, measuring **4,701,797 cycles** at the existing
setup/input/compute/output boundary. Simple-MNIST passed its six node cases and
complete-model case using its unchanged saved vector: **157,659 model cycles**;
all six node counts remain 54,871 / 5,409 / 5,411 / 5,409 / 113,603 / 13.
Thus the full Scala validation comprises 85 successful cases. Model tests cover
the tensor interface, not UART or physical board execution.

With verification disabled, regenerated 100 MHz/115200-baud P=1 FPGA designs
for both models reproduce all five saved production files byte-for-byte,
including SystemVerilog, FIRRTL and the parameter-memory resource. The comparison
is in `production-rtl-comparison.json`; reference identities and cycle results
are in `verification-identities.json` and `model-cycles.json`. Existing production
hardware cones therefore have no RTL changes from this milestone, and no new
Vivado implementation was needed to validate an unchanged cone. This is not
routed validation of the new, unintegrated fabric.

Existing current-MNIST routed reports were found and copied into
`recovered-route/`: they report 1,595 LUTs, 1,252 FFs, 131 BRAM tiles, 19 DSPs,
WNS +0.626 ns, WHS +0.051 ns, and zero setup/hold/pulse-width violations for a
10 ns clock, Vivado 2026.1 build 6511674, `xc7a200tfbv484-1`. They are recovered
evidence from a separate existing build, not a before/after experiment for this
change. New-fabric resource mapping, BRAM rounding and routed timing remain
unmeasured until synthesis/integration; no P>1 throughput claim is made.

## Remaining integration

The subsequent [scalar-lane milestone](parallel-scalar-execution.md) integrates
sequential/MaxPool lanes, response queues, output addresses and the commit barrier.
The following records the original integration dependencies; Conv/Linear parameter
delivery and parallel execution still remain outstanding.

Next, add lane traversal/work dispatch and tagged operand delivery above replicated
scalar chains, shared external parameter delivery, and per-result destination
queues. Connect their drain barrier to this fabric's physical commit barrier.
Keep Softmax scalar unless independent complete normalization groups exist.
Only then enable P>1 executor configuration and measure model scaling. Shared
parameter bandwidth, FIFO head blocking and conflict-heavy strides can limit
throughput; per-lane response delivery, cross-transaction coalescing and more
aggressive write scheduling are deferred optimizations. Wide priority/mux paths
grow with P and Q: synthesis and routed timing must be measured before integration
can claim 100 MHz closure or a resource improvement.
