# P=4 shared-control optimization

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Accepted result: routed WNS improves **+0.120→+0.151 ns**, with **27 fewer LUTs
and four fewer FFs**, unchanged cycles/BRAM/DSP, and 172 distinct passing tests.
The original control endpoint pair improves from +0.120 to +4.088 ns slack;
the design is now limited by the existing parameter-to-DSP path. Full checks
are recorded in acceptance.json (`build/shared-control-p4/acceptance.json`; historical path).

This milestone follows [the scaling audit](parallel-scaling-analysis.md). It changes only the banked dispatcher's response readiness; scalar arithmetic, parameter delivery, activation capacity, queue storage, arbitration and tensor ownership are unchanged. P=8/16 implementation is outside this milestone.

## Root cause and bounded change

The saved MNIST P=4 worst path starts at
`stage_2/dispatcher/metadata/deq_ptr_value_reg[1]/C` and ends at
`stage_2/traversal_2/windows/ic_reg[2]/R`, below `network/executor/banked/`.
It reads metadata from distributed RAM, combines the active mask with operand
FIFO readiness, accepts the fabric response, allows same-cycle fabric slot
reuse, accepts the next request packet, and reserves new traversal work.
The path has eleven logic levels, 2.046 ns logic plus 7.329 ns routing, and
WNS +0.120 ns. Intermediate ready/reservation nets have fanouts 49 and 40.
The endpoint is an FDRE synchronous window-boundary clear.

Evidence: baseline critical paths (`build/parallel-conv/static-mnist-route/p4/reports/critical_paths.rpt`; historical path).
Source chain: [BankedReadDispatcher.scala](../../src/main/scala/generator/BankedReadDispatcher.scala),
[BankedActivationMemory.scala](../../src/main/scala/memory/BankedActivationMemory.scala):68–75,
executor stage selection, and
[ConvLaneTraversal.scala](../../src/main/scala/control/ConvLaneTraversal.scala):62–76.

The readiness check is redundant under the existing reservation contract:

1. A lane credit is reserved before issuing its activation request and is released only when the scalar accepts the resulting operand.
2. Each credit therefore represents either an operand already in that lane's FIFO or a response still owed to it. Credits never exceed FIFO depth.
3. A returning active lane still owns an outstanding credit, so its FIFO occupancy is strictly below depth. Its enqueue cannot be blocked, even if its scalar consumer stalls.
4. Metadata enqueues with the accepted fabric request. The fabric cannot return that request until a later clock, and returns in order. Its response therefore has matching queued metadata.

`io.response.ready` is now simply `!reset.asBool`. Assertions still check
metadata existence, tag/mask alignment and available FIFO space for every
returning active lane. The metadata RAM selection and lane-ready reduction
are removed from the combinational response-ready cone. No source register, queue,
credit, arbitration priority or valid transfer is added or removed.
Ready can be asserted earlier when **no response is valid**; this is the only
intentional interface-waveform difference. Accepted transfers should remain
cycle-identical for legal reserved responses.

Independent lane eligibility still uses each lane's own credit count.
Simultaneous response retirement/request refill, metadata dequeue/enqueue,
operand enqueue/dequeue and credit reserve/release remain supported. Stage
reset cancels dispatcher state as before. Fabric restart, final physical write
commit, read drain and ownership exchange are untouched. P=1 production uses
the original executor and does not instantiate this dispatcher.

## Resource investigation before optimization

The original checkpoints were opened with matching Vivado 2026.1 build 6511674.
Expanded hierarchy reports and register inventories are saved under
build/shared-control-p4 (`build/shared-control-p4`; historical path).

| Routed hierarchy subtotal | P=2 LUT / FF | P=4 LUT / FF |
| --- | --- | --- |
| Activation fabric | 735 / 437 | 2,395 / 849 |
| Seven dispatcher parents | 558 / 417 | 1,038 / 781 |
| Their metadata FIFOs | 195 / 35 | 353 / 49 |
| Their operand FIFOs | 260 / 91 | 511 / 175 |
| Stage result FIFOs | 310 / 39 | 541 / 75 |

These are nested attribution views; cross-hierarchy LUT combining prevents
adding every row. See `p2-baseline-hierarchy.rpt`, `p4-baseline-hierarchy.rpt`
and `baseline-buffer-attribution.json`. At P=4 metadata uses 100 LUTRAM LUTs,
operand FIFOs 264, and result FIFOs 320. The source retains four fabric
transactions, eight operand credits/lane, two results/lane and metadata depth
eight. The integrated four-slot fabric bounds outstanding metadata to four,
but the generic dispatcher supports other fabric depths. No FIFO removal or
resizing is justified here merely by that integrated bound. The active mask
duplicates the fabric's response mask for alignment checks; removing its
storage is a separate change, unnecessary for breaking the critical path.

The P=2 Main Linear anomaly is now attributable to **address-register
replication**, not a hidden operand buffer. Each of its two feeders has
18 original address FFs plus 538 named replicas: 556 address FFs, inside a
580-FF `LaneLinear` subtree. At P=4 each feeder has 17 original address FFs
plus four replicas, inside a 40-FF subtree. The P=2 local hierarchy's 562 FFs
are its 556 address plus six neuron-counter FFs. The excess already appears
after synthesis. This establishes where the registers went; it does not prove
that deleting replicas would preserve timing. Parameter/feeder optimization
was deliberately left outside this change. See
linear-attribution.json (`build/shared-control-p4/linear-attribution.json`; historical path)
and `p{2,4}-linear-registers.tsv`.

## Verification and reproducibility

Baseline evidence remains in `build/parallel-conv/static-mnist-route/p4/`,
`static-fpga/` and its saved reference logs. Candidate evidence is isolated in
`build/shared-control-p4/`: original dispatcher source and identity hashes,
production `fpga/p{1,2,4}/`, scripts, test logs/JUnit reports and `route-p4/`.
No model, vector, constraint or scalar arithmetic source was regenerated or
edited. The candidate uses the same MNIST integer reference, seed 42, batch
one, precision 32/24, 100 MHz UART elaboration and 115200 baud.

The focused Verilator 5.044 run passes **121 cases in seven suites**:
`BankedReadDispatcherSpec`, `BankedActivationMemorySpec`, `LaneTraversalSpec`,
`ConvChannelAddressSpec`, `ParallelExecutionSpec`, `ParallelLinearSpec` and
`ParallelConvSpec`. Coverage includes conflicts, duplicate broadcasts,
independent stalls, saturation/recovery, ring wrap, simultaneous queue activity,
reset/restart with work outstanding, final write commit and ownership fencing.
Assertions also check reserved FIFO capacity on every valid response.

All three deterministic dispatcher accepted-event fingerprints match the
fresh baseline, including reservation/credit values, read/response transfers,
and consumed data/boundaries under stalls. All 20 physical-read fingerprints
and four saved Conv parameter-stress fingerprints also match. See
`dispatcher-trace-comparison.json`, `fabric-trace-comparison.json` and
`conv_parameter-trace-comparison.json`. The dispatcher test additionally emits
the fingerprints so later changes can be compared without changing hardware.

Generated P=1 production SystemVerilog is byte-for-byte identical to the saved
baseline. Instance counts and parameter declarations
match at P=1/2/4; the eight P=4 activation banks and unique parameter partitions
are unchanged (`structure-comparison.json`). All 46 MNIST model/reference
files covered by the previous identity manifest rehash correctly
(`mnist-input-identities.json`).

All **51 saved MNIST comparisons** pass exact integer equality: 16 expanded
nodes plus the complete model at each P. Every recorded node/model cycle,
stage cycle, lane acceptance/output count, activation traffic/conflict/stall
count and Conv parameter/delivery count matches the saved baseline. P=1's
uninstrumented physical traffic fields remain unavailable, not measured zero.
See model-trace-comparison.json (`build/shared-control-p4/model-trace-comparison.json`; historical path)
and `mnist-p{1,2,4}.log` / `model-reports/p{1,2,4}/`.

| P | Baseline model cycles | Candidate model cycles |
| ---: | ---: | ---: |
| 1 | 4,701,797 | 4,701,797 |
| 2 | 2,346,486 | 2,346,486 |
| 4 | 1,173,628 | 1,173,628 |

The final five-case dispatcher rerun additionally asserts that simultaneous
metadata retirement/refill actually occurs, observing 6/16/16 such clocks at
P=1/2/4 with unchanged fingerprints (`final-dispatch.log`). Repeated runs are
not added to the **172 distinct passing cases** (121 focused + 51 references).
No lost transaction, deadlock, incorrect destination or premature completion
was observed in these tests; this is simulation evidence, not formal proof.

## Timing, utilization and acceptance

Both runs use default synthesis, opt/place/phys-opt/route, six threads,
Vivado 2026.1 build 6511674, `xc7a200tfbv484-1`, and unchanged 10 ns board XDC.
No implementation directive, timing exception or target frequency changed.
No bitstream or board programming was performed.

| Whole FPGATop measurement | Baseline | Candidate | Change |
| --- | ---: | ---: | ---: |
| Synthesis LUT | 8,785 | 8,773 | −12 |
| Synthesis FF | 5,551 | 5,539 | −12 |
| Routed LUT | 8,208 | 8,181 | −27 |
| Routed FF | 5,597 | 5,593 | −4 |
| Routed BRAM tiles | 164 | 164 | 0 |
| Routed DSP | 72 | 72 | 0 |
| Setup WNS / TNS, ns | +0.120 / 0 | +0.151 / 0 | +0.031 WNS |
| Hold WHS / THS, ns | +0.037 / 0 | +0.047 / 0 | +0.010 WHS |
| Pulse WPWS / TPWS, ns | +3.750 / 0 | +3.750 / 0 | 0 |
| Fabric LUT / FF / BRAM | 2,395 / 849 / 16 | 2,367 / 849 / 16 | −28 LUT |
| Dispatcher subtotal LUT / FF | 1,038 / 781 | 995 / 777 | −43 LUT / −4 FF |
| Metadata subtotal LUT / FF / LUTRAM | 353 / 49 / 100 | 281 / 49 / 100 | −72 logic LUT |

Nested hierarchy totals must not be added to the whole-design deltas.
Operand/result FIFO storage is retained; their physical LUT counts change
511→538 and 541→544 through mapping/combining, with FF and LUTRAM counts
unchanged. This is a small global area improvement, not a broad resource
reduction. Evidence: candidate `route-p4/reports/{synth,route}_utilization.rpt`,
`route_hierarchy.rpt`, `full_hierarchy.rpt` and the retained baseline reports.

The former critical endpoint pair now has **six levels, 1.417 ns logic +
3.984 ns routing = 5.401 ns data delay and +4.088 ns slack**. Its maximum
data-net fanout falls from 49 to 40; the metadata RAM-output readiness chain
is gone. The remaining dependency uses metadata queue fullness/request
eligibility rather than the response active-mask RAM read. See
former_control_path.rpt (`build/shared-control-p4/route-p4/reports/former_control_path.rpt`; historical path).

The new global worst path is
`stage_0/convDelivery/weightMem_1/data_reg/CLKARDCLK` →
`stage_0/lane_0/conv/mac/accumulator_reg/B[11]`, below the same executor prefix.
It passes the existing bank/held-weight selection into the scalar MAC:
**two LUT levels, 2.696 ns logic + 3.496 ns routing = 6.192 ns**, with data-net
fanouts 4, 2 and 11. The DSP input setup requirement is 3.738 ns; comparing
data delays alone would overstate the whole-design timing gain. Neither ROM
mapping policy nor scalar arithmetic was edited. See
critical_paths.rpt (`build/shared-control-p4/route-p4/reports/critical_paths.rpt`; historical path),
`ConvParameterBanks.scala`, `operators/Conv.scala` and `operators/common/MAC.scala`.

All setup, hold and pulse-width failing endpoint counts are zero. All 17,755
routable nets are fully routed, with zero routing errors. `check_timing`
reports zero unclocked registers, unconstrained internal endpoints or loops.
Effective XDC active commands match the baseline; I/O paths were not ignored
and no bus-skew constraints were introduced. Clock interaction, exceptions,
CDC, DRC and methodology reports are retained. These checks establish
constrained internal 100 MHz closure, with the same existing unspecified
RESET/UART I/O delays and configuration/RAM advisories; they do not establish
external timing or board operation.

There are no DRC errors or critical warnings. The existing DSP input-pipeline
advisory `DPIP-1` increases from eight to nine, adding Main Linear lane 3's MAC
B input; other DRC summary categories and all methodology category counts
are unchanged. This mapping advisory is recorded, not waived or addressed by
changing scalar pipelines. Overall WNS improves by only **31 ps**: the old
control bottleneck is removed, but the remaining design still has little
100 MHz margin. No repeat-run robustness or higher-frequency claim follows.

## Remaining bottlenecks and P=8 readiness

The candidate meets this milestone's functional, cycle/traffic, resource and
internal timing acceptance checks. The gain is deliberately bounded; no extra
physical-optimization strategy or unrelated RTL change was used to improve it.

This removes a proven redundant readiness dependency without relaxing the
reservation or ownership contract. The new limiting parameter-to-DSP path is
outside this milestone's permitted optimization scope. It does not establish
P=8 readiness: shared bank arbitration/address routing, channel-crossing
conflicts and quadratic selection still need measured higher-P coverage.
A separate P=8 protocol/model and matching-route milestone is the next
acceptance step; do not extrapolate the remaining 0.151 ns margin into a
timing guarantee. No P=8/16 implementation was started here.
