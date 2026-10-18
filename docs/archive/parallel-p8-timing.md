# P=8 activation-fabric timing optimization

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

**100 MHz closure remains unmet.** The retained combinational candidate improves
routed WNS −1.764→−0.814 ns and saves 1,661 LUTs with exact integer results and
unchanged 589,249 cycles. Additional control registers were tested and rejected.

This milestone follows [P=8 validation](parallel-p8-validation.md), the
[scaling audit](parallel-scaling-analysis.md), and the
[P=4 dispatcher optimization](parallel-shared-control.md). It changes local
fabric selection, retirement and broadcast logic, preserving scalar arithmetic, memory banking/capacity,
parameter delivery, queue depths and tensor ownership.

## Baseline and source dependency

The preserved baseline is `build/parallel-p8/route-p8/post_route.dcp`, Vivado
2026.1 build 6511674, Artix-7 `xc7a200tfbv484-1`, default synth/opt/place/phys-opt/
route with six threads and unchanged board XDC / 10 ns `sys_clk`.
It uses 22,407 LUTs, 10,423 FFs, 173 BRAM tiles and 144 DSPs; model execution
is 589,249 cycles. Setup WNS is −1.764 ns, TNS −2,494.949 ns, with 3,529 failing
endpoints. Hold/pulse-width checks pass. Baseline checkpoint/report hashes are
preserved in `build/p8-timing/baseline/evidence-identities.json`.

The worst write path launches from `fabric/writeHead_reg[1]_replica/C` and
ends at `fabric/memoryA_bank_7/ram_reg/ADDRARDADDR[14]`, below
`network/executor/banked/`. It selects the queued head's addresses and remaining
mask, decodes candidate banks, priority-encodes a lane, then dynamically selects
that lane's address. The path has eight logic levels: 1.448 ns logic plus
9.817 ns routing (87.1% routing), largest data-net fanout 31. Related write-retire
logic reaches the held stage packet's enable. This crosses selection, physical
commit and same-cycle queue availability responsibilities.

The reported read path `fabric/readUsed_0_reg/C` → `fabric/needed_0_7_reg/D`
has thirteen levels, 2.890 ns logic + 8.748 ns routing and fanout 119. Its cone
selects a reserved slot/lane, compares the chosen full address for duplicate-read
broadcast, chooses the oldest slot, and clears issued operands. Neither path is
scalar arithmetic or the removed dispatcher response-readiness reduction.

## Candidate 1: one-hot write selection

`BankedActivationMemory.scala` retains the lowest-lane priority grant as one-hot
through address/data selection and commit accounting. Head packet selection is
shared explicitly; binary encode followed by dynamic lane indexing is removed.
Address/data selection is computed once per bank and shared by both ping-pong
buffers. Queue readiness uses grant bits, never selected write data.

No register, storage, latency or reset behavior changes. A nonempty candidate
mask selects exactly the same lowest lane as before; an empty mask cannot issue
a physical write. Oldest-head ordering, one write/bank/clock, remaining-mask
updates, simultaneous retirement/refill and final physical-commit barrier remain
unchanged. Disabled bank address/data values may differ and are unobservable.

The existing observed-memory test now fingerprints physical writes and accepted
responses with cycle positions, in addition to physical reads. Its unchanged-
fabric baseline passes 38 cases. All **161 focused candidate cases pass** in
six memory/dispatcher/traversal/parallel-execution suites. All 28 physical-write,
27 physical-read and 27 accepted-response fingerprints match, including cycle
positions; four dispatcher and six Conv parameter-stress fingerprints also
match. Evidence: `write-onehot/focused.log`, `focused-reports/` and
`focused-trace-comparison.json`, below `build/p8-timing/`.

P=1 production SystemVerilog is byte-identical to the accepted baseline. P=2/4/8
parameter declarations are unchanged. P=8 retains sixteen activation banks
(total 50,176 INT8 rows) and all 64 exact reconstructed parameter partitions
(421,408 INT8 weights plus 234 INT32 biases). Evidence: `lower-p-structure.json`,
`structure.json` and the saved production `fpga/p{1,2,4,8}/` outputs.

All **17 saved P=8 MNIST comparisons pass** (16 expanded nodes plus the
complete model), using unchanged seed-42 artifacts/reference inputs, batch one,
precision 32/24 and Verilator 5.044. Model execution remains **589,249 cycles**;
all 17 measured node/model cycle counts, 22 stage records, 176 lane records,
22 parameter records and 22 delivery records match the saved baseline. These
include stalls/conflicts/broadcast counters. Evidence: `write-onehot/mnist-p8.log`,
`model-reports/p8/` and `model-comparison-p8.json`. This is exercised simulation
evidence, not formal equivalence or board execution.

Candidate 1 synthesis uses **21,052 LUT / 10,336 FF / 173 BRAM / 144 DSP**,
versus baseline synthesis 22,837 / 10,341 / 173 / 144. Its fabric subtotal is
6,822 LUT / 1,694 FF / 16 BRAM versus 8,635 / 1,699 / 16. These are synthesis
measurements, not routed acceptance.

Routed measurements are recorded below.

## Candidate 1 routed outcome and next dependency

Candidate 1 fully routes at **20,615 LUT / 10,414 FF / 173 BRAM / 144 DSP**,
with fabric subtotal **7,058 LUT / 1,700 FF / 16 BRAM**. Setup WNS is
**−1.964 ns**, TNS **−2,613.342 ns**, 3,289 failing endpoints. Hold is +0.044 ns,
pulse width +3.750 ns, with no failing hold/pulse endpoints or unconstrained
internal endpoints. Active constraints match the original P=8 route exactly;
there are no timing exceptions. This is an area improvement and a global
setup regression, so it is not accepted as timing closure.

Checkpoint inspection shows the write-head-to-A-bank-7-address path family now
passes at +0.503 ns (seven levels, 1.460 ns logic + 7.418 ns routing). The global
worst path instead reaches `stage_2/packet_data_7_reg[6]/CE` from
`fabric/writeHead_reg[1]/C`: eleven levels, 1.956 ns logic + 9.517 ns routing,
with data-net fanout up to 212. It traverses physical grant/retirement, fabric
write readiness and held stage-packet capture. The readUsed→needed endpoint
pair still fails at −1.102 ns (fourteen levels, 2.862 + 8.241 ns).
See `write-onehot/hardware-results.json` and `route/reports/` files
`critical_paths.rpt`, `write_head_paths.rpt`, and `read_issued_path.rpt`.

Placement estimates improve to at most 2×2 global / 4×4 short congestion regions,
from baseline 16×16 / 16×16. This local routing-pressure improvement does not
remove serial control dependencies or establish closure.

## Candidate 2: factored retirement and read broadcasts

The second candidate retains the one-hot payload selection and makes two local
combinational changes justified by those remaining routed paths:

- **Write retirement:** evaluate whether remaining lanes have distinct banks
  per queued slot, then select the head's single-bit result. With one physical
  write per bank each clock, all remaining lanes commit in that clock exactly
  when no pair conflicts. Queue readiness no longer waits for lane-priority
  selection and physical-grant aggregation. The empty-mask/inactive cases
  preserve the old Boolean predicate. A verification-only assertion compares
  retirement to the original physical-commit predicate every clock.
- **Read issue/broadcast:** compare each pair's row addresses once per slot,
  before arbitration, sharing symmetric comparisons across banks. A requesting
  lane and the selected lane already match the same bank, so equal rows mean
  equal complete addresses. Broadcast masks select these equality results
  instead of comparing against a priority-selected full address. Slot validity
  gates candidate-slot selection, avoiding its fanout through every lane's
  priority and broadcast cone.

There are no new source registers or pipeline stages. Priority remains lowest
lane within the oldest eligible slot for each read bank, and lowest lane within
the oldest write head. Response FIFO order, physical commits, reservation
capacity, restart/reset and simultaneous retirement/refill are preserved.
All **161 focused cases pass** again, including the retirement assertion.
All physical issue, response and other deterministic fingerprints match the
baseline (`factored-control/focused-trace-comparison.json`).

The factored-control candidate also passes all **17 saved P=8 comparisons**:
complete-model execution remains **589,249 cycles**, and all recorded node/model
cycles and stage/lane/parameter/delivery counters match the original P=8 baseline
(`factored-control/mnist-p8.log`, `model-reports/p8/`, `model-comparison-p8.json`).
P=1 production RTL remains byte-identical, all P=2/4/8 parameter declarations
match, and the P=8 bank/ROM reconstruction and 56 source-register declarations
remain unchanged (`lower-p-structure.json`, `structure.json`).

## Candidate 2 routed outcome

The factored-control route uses **20,746 LUT / 10,413 FF / 173 BRAM / 144 DSP**,
with fabric subtotal **6,873 LUT / 1,697 FF / 16 BRAM**. WNS improves to
**−0.814 ns**, TNS to **−71.373 ns**, and failing endpoints to **465**.
Hold (+0.035 ns) and pulse width (+3.750 ns) pass; there are zero routing errors,
unconstrained internal endpoints or timing exceptions. It remains a setup
failure, despite 1,661 fewer LUTs and ten fewer FFs than the original route.

The original readUsed→needed pair now passes at **+1.468 ns** (eight levels,
1.678 ns logic + 6.800 ns routing). The worst reported needed update passes
by only +0.002 ns. Address selection still has residual violations: a queued
read address's bank bit reaches a BRAM address at −0.577 ns, and the worst
write-head-to-bank-7-address path is −0.220 ns. Path migration and placement
changes mean the candidate-1 write-address improvement was not a guarantee for
all later routes. See `factored-control/route/reports/{critical_paths,
write_head_paths,read_issued_path,read_issue_paths}.rpt`.

The global worst path is now **executor `state_reg[0]/C` → Conv1 lane 7 MAC
`accumulator_reg/CEA2`**: nine levels, 1.634 ns logic + 8.817 ns routing,
maximum data-net fanout **501**. It passes the stage's activation/reset decode,
Conv parameter RR arbitration and accepted-operand enable, rather than scalar
arithmetic. Source ownership is `BankedModelExecutor.scala` stage activation,
`ConvParameterBanks.scala` request/grant gating, and the unchanged MAC enable.

## Candidate 3: register existing-boundary control metadata

After the two combinational candidates, the third attempt targets those measured
remaining dependencies without adding a transaction pipeline stage:

- Register one-hot bank metadata on the same edge as each queued read/write
  packet. Physical issue no longer decodes bank bits after selecting packet
  fields. Metadata stays with the slot during stalls and serialization; the
  unchanged remaining/needed masks determine eligibility. Verification-only
  assertions compare the cached bank with the stored address for every eligible
  lane. Data RAMs, address mapping, queue depth and response capacity are unchanged.
- Register each stage's activation decode alongside the executor state, using
  **next-state and next-stage-index** values. This preserves the original active
  expression on every clock, including launch, completion, reset and restart,
  while removing global state decode from the stage reset-to-parameter-grant
  cone. An assertion checks equality to the original expression. There is no
  additional start/issue clock and no scalar arithmetic change.

This intentionally adds metadata/control FFs. Their routed cost and timing
benefit must be measured; fewer logic levels alone do not establish acceptance.

All **161 focused cases pass** for candidate 3, with all baseline physical-write,
physical-read, response, dispatcher and parameter fingerprints unchanged.
P=1 production RTL is still byte-identical; bank counts, logical data capacity
and all parameter partitions are unchanged. At P=8 the source adds 512 bank-mask
metadata bits (`2*4*8*8`) and seven stage-active bits. These are control state,
not extra activation or learned-parameter capacity; actual mapped FF cost is a
separate measurement. Evidence: `registered-control/{focused.log,
focused-trace-comparison.json,lower-p-structure.json,structure.json}`.

Candidate 3 passes all 17 saved P=8 comparisons with exactly 589,249 model
cycles and all recorded counters unchanged. Its route nevertheless regresses
from candidate 2: **21,257 LUT / 10,746 FF / 173 BRAM / 144 DSP**,
**−1.120 ns WNS / −353.504 ns TNS**, **1,352 failing endpoints**.
Fabric utilization is 7,305 LUT / 2,019 FF / 16 BRAM. Hold +0.035 ns and pulse
width +3.750 ns pass, with zero unconstrained internal endpoints or route errors.

The write-head-to-bank-7 path passes at +0.144 ns and the original readUsed→needed
pair at +2.572 ns, but a different cached-bank→needed path fails at −0.285 ns.
The worst stage-active→Conv MAC enable path remains nine levels and 498-load
reset fanout (1.572 ns logic + 8.790 ns routing); parameter ROM→DSP data paths
also fail, at up to −0.849 ns in the reported ten paths. Thus registering decode
metadata moves the problems and adds FFs without closing the design. Candidate 3
is rejected; its source, exact verification and checkpoints remain preserved in
`registered-control/`. Its executor-state and cached-bank changes are **not in
the retained source**.

## Retained bounded candidate and acceptance

Candidate 2 is retained as a reviewable, **not 100 MHz accepted** optimization.
It is the best measured bounded result: 1,661 fewer routed LUTs, ten fewer FFs,
unchanged BRAM/DSP and cycles, WNS improved by 0.950 ns, and TNS reduced from
−2,494.949 to −71.373 ns. No additional pipeline, cached bank metadata or
registered stage activation is retained. `BankedModelExecutor.scala` is restored
to the baseline. Regenerated P=1/2/4/8 production RTL is byte-identical to the
preserved candidate-2 RTL (`factored-control/final-generated-comparison.json`).

| Routed metric | Original P=8 | Write one-hot | Factored control (retained) | Registered control (rejected) |
| --- | ---: | ---: | ---: | ---: |
| Model cycles | 589,249 | 589,249 | 589,249 | 589,249 |
| LUT / FF | 22,407 / 10,423 | 20,615 / 10,414 | 20,746 / 10,413 | 21,257 / 10,746 |
| BRAM / DSP | 173 / 144 | 173 / 144 | 173 / 144 | 173 / 144 |
| WNS, ns | −1.764 | −1.964 | **−0.814** | −1.120 |
| TNS, ns | −2,494.949 | −2,613.342 | **−71.373** | −353.504 |
| Failing setup endpoints | 3,529 | 3,289 | **465** | 1,352 |
| Fabric LUT / FF | 8,908 / 1,707 | 7,058 / 1,700 | **6,873 / 1,697** | 7,305 / 2,019 |

Every route is fully routed under identical active board constraints, with
zero hold/pulse-width failures, unconstrained internal endpoints or exceptions.
These conditions do **not** compensate for negative setup slack. No candidate
has met the 100 MHz acceptance requirement. No clock relaxation, timing waiver,
scalar arithmetic modification, ROM partition change or P=16 implementation was
used. Baseline RESET/UART external I/O delays remain unspecified, and no board
or UART latency/signoff claim follows from these internal timing checks.

The retained P=8 DRC warning classes/counts match baseline. RAM collision,
RAM/DSP pipelining and missing external-delay methodology warnings remain;
there are no DRC errors or critical warnings. The disappearance of TIMING-16
large-violation warnings does not mean setup passes. P=4 methodology classes
and counts also match its baseline; its DRC report-limit warning count changes
from two to three and DSP input-pipeline warnings from nine to eight. These
are report/mapping differences, not new timing exceptions. Full summaries are
in `build/p8-timing/final-methodology-check.json`.

## Lower-P compatibility and reproducibility

The retained source has no new pipeline or source registers. P=1 production RTL
is byte-identical to the original implementation; P=2/4/8 bank/parameter structure
and saved input identities match. All 161 focused cases were rerun for each
candidate, including lower-P conflicts, broadcasts, stalls, reset/restart and
physical commits. Saved P=8 node/model equality and every recorded cycle/traffic
measurement also pass for every candidate.

Fresh retained-candidate complete-model comparisons pass at every lower P:

| P | Saved cycles | Fresh cycles | Integer output / recorded traffic |
| --- | ---: | ---: | --- |
| 1 | 4,701,797 | 4,701,797 | Exact match |
| 2 | 2,346,486 | 2,346,486 | Exact match |
| 4 | 1,173,628 | 1,173,628 | Exact match |
| 8 | 589,249 | 589,249 | Exact match, including 16 saved node comparisons |

At P=1/2/4 each comparison includes seven stage records and 7/14/28 lane
records. P=2/4 also match all seven parameter and delivery records; those
counter families are not instrumented at P=1, rather than measured as zero.
Evidence is `factored-control/mnist-p{1,2,4}.log`, `model-reports/p{1,2,4}/`
and `model-comparison-p{1,2,4}.json`. This adds three complete-model cases to
161 focused cases and 17 P=8 saved comparisons: **181 passing configured cases**
for the retained candidate, without counting repeated candidate runs twice.

A matching retained-candidate **P=4 route closes 100 MHz**: **+0.150 ns WNS /
0 TNS**, hold +0.049 ns, pulse width +3.750 ns, with no failing endpoints,
routing errors, unconstrained internal endpoints or exceptions. It uses
**7,627 LUT / 5,585 FF / 164 BRAM / 72 DSP**, versus accepted P=4 baseline
8,181 / 5,593 / 164 / 72 and +0.151 ns WNS. The 1 ps slack difference is not
presented as a timing gain; closure is preserved with 554 fewer LUTs and eight
fewer FFs. Its worst path is Conv2 lane-2 requantization-valid → lane-3 MAC enable,
seven levels, 1.641 ns logic + 7.278 ns routing. Evidence:
fresh P=4 timing (`build/p8-timing/factored-control/route-p4/reports/route_timing.rpt`; historical path),
utilization (`build/p8-timing/factored-control/route-p4/reports/route_utilization.rpt`; historical path),
`critical_paths.rpt` and `hardware-results-p4.json`.

All implementations use Vivado 2026.1 build 6511674, six threads, the same
Artix-7 part, default directives and identical active 10 ns board constraints.
Production generation uses verification off; simulation uses verification on,
Verilator 5.044, integer seed-42 reference, one vector, batch one and precision
32/24. `configuration.json`, `source.patch`, source snapshots, `fpga/`, JUnit
reports and logs are isolated under each candidate in `build/p8-timing/`.
The original baseline is never overwritten. The unchanged reference manifest
is `verification/vectors/mnist_int8/reference.json`; the 46 input identities are
retained in `mnist-input-identities.json`. Runtime-only temporary guest swap
used to avoid the prior VM OOM has been removed (`runtime-swap-cleanup.log`).

Source locations in the retained
[fabric](../../src/main/scala/memory/BankedActivationMemory.scala) are row-equality
sharing/read arbitration at lines 87–130, one-hot write selection and per-slot
retirement at 181–215, physical bank writes at 248–257, and the retirement
equivalence assertion at 283–284. Test-only physical-write/response fingerprints
are in [BankedActivationMemorySpec](../../src/test/scala/memory/BankedActivationMemorySpec.scala).
The original executor and every other production/configuration source match
their saved identities. Final checks cover all 46 input files, seven baseline
checkpoint/report identities and all 64 parameter-partition files
(`build/p8-timing/final-identities-check.json`).

The retained routed evidence is available as
timing summary (`build/p8-timing/factored-control/route/reports/route_timing.rpt`; historical path),
critical paths (`build/p8-timing/factored-control/route/reports/critical_paths.rpt`; historical path),
hierarchical utilization (`build/p8-timing/factored-control/route/reports/full_hierarchy.rpt`; historical path),
and machine-readable measurements (`build/p8-timing/factored-control/hardware-results.json`; historical path).
The checkpoint is `build/p8-timing/factored-control/route/post_route.dcp`;
candidate snapshots and rejected experiments are retained beside it under
`build/p8-timing/`. These ignored build artifacts must accompany this report
when reproducing the measured comparisons.
The final acceptance record (`build/p8-timing/factored-control/acceptance.json`; historical path)
records all 181 passing configured cases and explicitly rejects P=8 100 MHz
production readiness because setup timing fails.

Focused verification uses `BankedReadDispatcherSpec`,
`BankedActivationMemorySpec`, `LaneTraversalSpec`, `ParallelExecutionSpec`,
`ParallelLinearSpec` and `ParallelConvSpec`; saved MNIST verification uses
`generator.ModelReferenceTest` and `top.ModelTopTest`. The preserved
`build/p8-timing/verify-lower-p.sh` records the exact lower-P simulator command;
`run-route.sh` and `run-route-p4.sh` reproduce the default implementation flow
from each candidate's saved production RTL. No tracked synthesis script or
constraint was modified.

## Next justified milestone and P=16 implications

The bounded local changes do not establish P=8 100 MHz acceptance. The next
milestone should explicitly address these remaining dependency families:

1. **Register the per-bank issue decision at the reserved-request boundary.**
   The cross-slot oldest-first selection, lane/broadcast routing and `needed`
   update still form a long single-cycle loop. An issue register must retain
   slot identity, row, lane mask and buffer ownership; clear/reserve work once,
   cancel on reset/restart, and return responses only after physical RAM issue.
   Preserve independent-bank progress, ordered delivery and retire/refill credits.
2. **Separate parameter arbitration/admission from scalar acceptance.** The
   501-load stage-reset qualification feeds eight-way RR grants and MAC enable;
   the registered-reset experiment did not remove that arbitration cone.
   A local grant/operand boundary must preserve independent lane readiness,
   response alignment and reset behavior rather than pipeline scalar arithmetic.
3. **Check parameter-response capture/selection into existing hold storage.**
   ROM→bank/held-weight selection→DSP B-input setup is an additional measured
   limit. Reuse existing response/hold capacity where possible; adding a blanket
   duplicate operand buffer is not justified by this investigation.

These are architectural timing boundaries to design and verify separately,
not implemented fixes or promised slack gains. Added latency, changed cycles,
queue occupancy and parameter-response timing would need explicit measurement
against this preserved baseline. Avoid another bank-decode-only register pass:
that failed to close the cross-slot loop and increased FF cost.

P=16 should wait for accepted P=8 closure. Bank/lane selection and shared address
routing still grow faster than the arithmetic datapaths; source-level comparison
sharing does not remove physical fanout or route delay. The rejected one-hot
metadata cache alone grows from 512 to 2,048 source bits at fixed four slots
when P doubles, before synthesis pruning. More lanes also amplify small-ROM
fragmentation and small-stage imbalance. No P=16 implementation, routing,
frequency guarantee or linear resource/performance projection follows here.
