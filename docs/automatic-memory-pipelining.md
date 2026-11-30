# Automatic memory pipelining

`PIPELINING=0` (default) retains the original hardware. `PIPELINING=1` enables
structural pipeline selection; there is no user-facing depth setting.

The [V9 timing-first experiment](automatic-pipelining-v9.md) adds one automatic
elastic Requantize-output boundary to the retained V8 implementation. Its
software evidence and verification limits are recorded there; V9 has no new
synthesis or routed timing evidence.

Version 7 passes standard routed 100 MHz timing for the measured MNIST P16
dual-port (+0.371 ns WNS) and scalar (+0.246 ns) configurations. P32 dual-port
still fails (-0.153 ns WNS, 61 setup endpoints); the two-target closure goal
remains incomplete. Strict numerical checks pass, with inference-cycle overhead
of 0.220%, 0.403% and 0.420% respectively. See the
[closure measurements and remaining limits](automatic-memory-pipelining-timing-closure.md).

The [V8 investigation](automatic-memory-pipelining-v8.md) records the requested
eight-thread P32 baseline's routing failure and complete diagnostic endpoint
audit. The retained version 8 candidate adds structural RAM-response capture.
Focused protocols, exact saved-MNIST checks and disabled/P16 RTL preservation
pass. Its first P32 route is legal but fails setup at -1.538 ns WNS. A separately
registered consumer-response experiment passes functional and synthesis checks
but fails standard routing and is rejected. A coherent stage-control cut is now
being evaluated from the legal RAM-capture baseline. Fresh P16 dual-port and scalar checks retain timing closure at
+0.515 ns and +0.474 ns WNS respectively. P32 closure is unproven.

```bash
make fpga-build MODEL=mnist PARALLELISM=16 PIPELINING=1
make test-model MODEL=mnist PARALLELISM=4 PIPELINING=1
sbt -Dnn2hl.pipelining=1 -Dsimulator=verilator 'testOnly memory.BankedActivationMemory*Spec'
```

The flag reaches forked Scala generation/test JVMs, RTL identity, Vivado project
settings and build receipts. Enabled default directories append `-pipeline`
after the optional `-dual` suffix. Explicit directory overrides still work.
CI accepts `--pipelining 0|1` or `PIPELINING` in the environment and separates
enabled result directories. Legacy receipts without the field mean disabled.

Board elaboration reports the selection and writes `memory-pipeline.json`.
Identity includes the complete plan: strategy version, enabled state, lanes,
banks, slots, capacity, boundaries, stage count and additional read latency.
Version 8 also records storage width, RAM-response data groups and estimated
return connections, and rejects earlier enabled sidecars. Source and RTL
hashes also protect cache reuse. Original disabled artifacts without a pipeline
sidecar remain readable.

## Selection strategy

The planner supports six explicit transaction boundaries: read classification,
read eligibility, write eligibility, physical write commands, physical RAM-response
capture and external response delivery. Selection uses the bank,
lane and reservation-slot geometry at elaboration; it cannot predict routed
slack. `PIPELINING=0` excludes all boundaries and their state.

Version 8 adds RAM-response capture when existing read eligibility is selected,
capacity exceeds the bank count, and `lanes × banks × slots × dataWidth > 8192`.
It captures issued slot/mask/data before lane assembly, using narrow slot-local
data copies and shared per-port identity. It adds one read cycle while retaining
reservations through external delivery. Current 8-bit P16 plans are unchanged;
P32 dual selects the candidate. See the V8 report for validation status.

The stage-control candidate registers active/running enables and the accepted
start pulse together when more than one stage has over 128 scalar instances
in total. Current P32 has 171, current P16 has 91. This adds one launch clock per
stage while cutting the measured root-state reset/acceptance path. `stage_control`
metadata records the instance counts and launch latency separately from memory
latency. The consumer-delivery prototype and its failed physical result are
preserved in the V8 report; it is no longer selected or instantiated.

At selector scores above twelve, read classification captures each reserved
request before candidate preparation. It selects between two entry formats
using T=lanes×slots×banks², a proxy for one-hot broadcast-selection footprint.
At T≤16,384 it captures bank identities and symmetric row-equality relationships;
candidate priority selects those registered relationships. Static dual-port
lane halves have separate equivalence sets.

Above that budget it captures per-slot/per-port eligible logical lanes instead.
These masks clear only on actual RAM issue, and candidates exclude their current
mask when preparing a successor. New reservations start with zero candidate
exclusion masks. Priority and selected-address duplicate comparison then operate
from port-local registered eligibility, separating shared needed/prepared/bank
decoding from the candidate data cone. This avoids the large row-selection mux
network observed in the dense P32 trial. Both formats add one initial read cycle
and preserve consecutive conflicting issues. Metadata records
`read_classification_format` and `estimated_classification_terms`; these are
structural estimates, not predictions of LUT utilization or routed slack.

Read eligibility retains the version 2 rule below. The same selector budget
selects a write-command register between head/port arbitration and RAM issue.
The response register is selected when ceil(log2(lanes)) + ceil(log2(slots)) + 1
exceeds six, with more than one slot. This separates the arrival reduction and
head mux from downstream refill acceptance. Production four-slot P16/P32
fabrics select read eligibility, write eligibility, write commands and response
delivery in scalar and dual-port layouts. P16 scalar
and P32 additionally select read classification; P16 dual retains four boundaries.

When the selector score exceeds ten, write eligibility is also registered per
reserved slot/physical port. It captures the lowest-lane candidate's address,
data and lane identity from the registered packet. An `unissued` mask tracks
command reservations independently of the original `remaining` physical-commit
mask. A stalled candidate holds; command capture prepares its successor on the
same edge. Acceptance overrides all old preparation/reservation state on reuse.
Head lookahead then selects already registered candidates, separating the routed
command/completion feedback path from bank decode, lane priority and payload mux.

With registered write eligibility and a completion score above six, completion
metadata also crosses those existing write boundaries. Each port captures
whether its candidate exhausts its unissued lanes. Command capture combines
these bits into a valid final-command tag; that tag retires the packet only on
physical issue. The physical commit mask assertion remains unchanged. This
removes the wide physical-mask reduction from head lookahead, without adding
another data-latency cycle. Metadata reports `registered_write_completion`.

Commands retain source slot, logical lane, address and data; physical port is
their static vector index. In-flight lanes remain uncommitted and are excluded
from successor arbitration. Only actual enabled RAM writes update `committed`
and remaining masks. A head may retire on its final physical commit edge;
lookahead can prepare the next queued packet on that edge. RAM accepts every
enabled command, so there is no internal command backpressure. Queued commands
are cancelled by reset/restart. Buffer ownership remains fenced by the original
write reservations through physical commit.

Registered responses retain the entire data/mask/tag payload under stall. The
original request slot remains reserved until external response consumption;
next-head replacement supports consecutive completed responses and same-edge
slot retirement/reacceptance. No traversal or Conv cache timing assumption is
used to infer acceptance. Reset/restart cancels the output register as well.

Metadata reports each selected boundary, separate additional read/write
latencies, `stage_count` (number of boundaries) and `depth` (maximum added
latency on either direction). With all boundaries selected, these are three read
cycles, two write cycles, five boundaries and depth three. Arbitration conflicts
and backpressure can add further latency. These are added boundaries for
RAM-backed transactions; all-padding requests complete without RAM service and
need not wait for classification/candidate preparation.

See [timing-closure work](automatic-memory-pipelining-timing-closure.md) for
current validation and measured costs. The following sections retain the
**version 2** investigation and measurements; they do not validate version 7.

## Retained selection strategy, version 2

The initial supported pattern registers per-slot bank eligibility, selected
address and duplicate broadcast mask, before circular slot arbitration. Only
this one additional boundary and the original depth-zero path are implemented.

For L lanes, B physical banks and S request slots, use l=ceil(log2(B)),
s=ceil(log2(S)), and d=1 when B and capacity both exceed one (zero otherwise).
The complexity score is d+2l+2s+[S>1]: bank test, lane priority/address selection,
circular priority and slot payload mux. Each scalar port sees B=L possible lanes;
each dual port sees only its static half, B=L/2. The score estimates binary
selection complexity, **not actual LUT levels, routed delay or WNS**.

Enable the eligibility boundary when the flag is on, l>0, S>1 and score>6.
Six is a conservative selector-complexity budget for separating cascaded lane
and slot networks. No model name, tensor dimensions or parallelism threshold
controls placement. Single-eligible-lane ports and singleton slot queues retain
the original implementation; an arbitration-only pipeline would need a separately
verified pattern. Higher scores do not silently introduce unverified deeper cuts.

Production banked execution uses four request slots:

| Layout / P | Banks per buffer | Score | Depth / added read cycle |
|---|---:|---:|---:|
| Scalar executor / 1 | 1 | existing scalar path | 0 / 0 |
| Scalar banks / 2 | 2 | 8 | 1 / 1 |
| Scalar banks / 4 | 4 | 10 | 1 / 1 |
| Scalar banks / 8 | 8 | 12 | 1 / 1 |
| Scalar banks / 16 | 16 | 14 | 1 / 1 |
| Scalar banks / 32 | 32 | 16 | 1 / 1 |
| Dual-port banks / 2 | 1 | 5 | 0 / 0 |
| Dual-port banks / 8 | 4 | 10 | 1 / 1 |

The motivating measured path is documented in
[mnist-p16-timing-investigation.md](mnist-p16-timing-investigation.md) and
[banked-arbitration-timing-optimization.md](banked-arbitration-timing-optimization.md).
Elaboration cannot discover physical failures. Placement/routing feedback informed
the correction below; there is no hidden Vivado optimization loop in the generator.

## Request lifetime and timing

Acceptance captures the original request, tag, lane validity, padding and needed
mask in an existing reserved slot. A per-slot `prepared` bit starts false.
On the following edge, all read ports independently capture their first candidate
from those **registered** addresses and needed bits. Preparation never bypasses
the request register using incoming traversal addresses or request readiness.

Each port/slot candidate holds valid, address and broadcast mask. Static array
position carries port and slot identity. Tags and padding remain in the reserved
request slot until ordered response consumption. Whole-buffer ownership remains
fixed while any reservation exists, so candidates cannot cross source epochs.

A candidate holds while another slot wins. Issue clears its mask from `needed`
and simultaneously captures its successor, computed from remaining lanes.
The current mask is excluded without putting the arbitration grant in the next
address/mask data cone. The first preparation ignores stale masks from the prior
slot occupant. Acceptance has priority over preparation when recycling a slot.
Duplicate rows still broadcast through one physical read per eligible port.

```text
cycle before edge    k          k+1          k+2          k+3          k+4
request.fire        accept
request slot        capture ------------------------------------------>
candidate                      prepare      refill/hold
RAM read-enable                             issue
RAM response + tag/mask                                   capture
FIFO response                                                         consume*

* once every enabled lane has returned and response.ready is true
```


The added cycle precedes physical issue. RAM and pending-response bookkeeping
retain the original one-cycle synchronous behavior after issue reaches RAM.
Padding-only requests need no physical read and can complete without waiting
for preparation. Candidate stages advance independently through clock enables;
RAM always accepts an enabled issue. Response stalls retain slot credit and
backpressure new requests while reserved reads can continue.

`readCount` includes unprepared requests, candidates, RAM responses and held FIFO
results until consumption. Existing configure/completion barriers therefore
account for the new work before ownership changes. Reset/restart cancels the
prepared bits and candidate validity along with all existing reservations.

With `PIPELINING=0`, Scala elaboration excludes every prepared/candidate register
and retains the original selector. The original-versus-disabled SystemVerilog
comparison at P=1/4/16 is repeated after this correction. Raw source comments and
line numbers inside assertion messages differ; hardware statements are compared
with only those diagnostics and the temporary comparison class name normalized.

## Functional verification and throughput

Native simulation uses Verilator 5.044, Chisel 3.6.1 and ChiselTest 0.6.2.
References were preserved: one-vector integer MNIST manifest
`verification/vectors/mnist_int8/reference.json`, SHA256
`80a07ba85da0fcf0ed5e93636df1b2d7cc2346363ee140dbb30318ef34fe2593`.
No model artifacts or vectors were regenerated.

The corrected implementation passed:

- Structural selection/emission checks through P=32, including disabled and
  dual-port cases, and strict versioned identity tests.
- Four P=16 memory cases covering conflicts, broadcasts, masks, response stalls,
  ownership completion and reset/restart.
- Singleton/eight-slot wraparound and resets after acceptance, candidate
  preparation and physical issue.
- Six P=4 execution-controller cases, including repeated inference, both stall
  schedules, reset/reload, Conv windows and view-only completion.
- P=32 competing requests, broadcasts, ordering and consecutive issue checks.
- All 208 Python tooling tests.

The complete corrected memory/controller run passed **87 tests across three
suites**. The corrected saved-model matrix also passed at every P listed below. Earlier 101-test results and zero-latency cycle measurements
belong to the rejected prototype, not this corrected architecture. Completed logs
are under `build/automatic-memory-pipeline/validation/`; corrected logs are added
there separately.

A saturated four-bank test accepted 32 back-to-back transactions, returned all
128 values with exact tags and masks, and issued **32 consecutive physical reads
per bank**. Total time was 36 cycles: 32 service cycles plus four startup/drain
cycles. Thus the new preparation stage adds one startup cycle, with no compulsory
idle cycle between requests. Four reservations sustain one issue per port/cycle.

For the corrected P=16 mixed 80-transaction test, 686 physical reads took 364
cycles, versus 349 in the original/prototype schedule. A fully conflicting
16-lane transaction takes 20 cycles (previously 19), with 16 consecutive issues;
a contiguous transaction takes five cycles (previously four), with all 16 ports
issuing together. Mixed-workload timing includes deliberate response stalls.

## Execution measurements

Corrected MNIST P=16 is integer-exact at **305,714 execution cycles**, versus the
fresh disabled measurement **305,161**: **+553 cycles (+0.181%)**. Transaction
cycles, including loading/output drain, are 305,773 versus 305,219. The additional
output read accounts for the extra cycle beyond execution's increase.

| Stage | Disabled cycles | Enabled cycles | Increase | Physical reads in both |
|---|---:|---:|---:|---:|
| Conv1 | 25,128 | 25,130 | 2 | 784 |
| Pool1 | 1,972 | 2,308 | 336 | 25,088 |
| Conv2 | 226,166 | 226,182 | 16 | 6,272 |
| Pool2 | 994 | 1,190 | 196 | 12,544 |
| Linear1 | 50,204 | 50,205 | 1 | 25,088 |
| Linear2 | 270 | 271 | 1 | 128 |
| Softmax | 420 | 421 | 1 | 30 |

Both have seven controller transition cycles beyond the stage sums. Physical
reads remain 69,934. Read-stall cycles increase from 204 to 1,116, mostly in
latency-sensitive pooling: Pool1 9→726 and Pool2 195→390. Write stalls remain
23,394. Aggregate stage read rate is 69,934/305,714 = 0.2288 reads/cycle summed
across ports; this includes computation and writes and is not peak RAM throughput.
Operand reservation depth remains eight and request slots remain four.
Corrected saved-reference results (disabled counts supplied; P=16 also measured
freshly disabled). P=1 retains the scalar path. All outputs match exactly.

| P | Disabled cycles | Enabled cycles | Increase | Increase % | Stage physical reads | Read stalls | Write stalls |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 4,701,000 | 4,701,000 | 0 | 0.000% | — | — | — |
| 2 | 2,346,866 | 2,351,693 | 4,827 | 0.206% | 246,062 | 0 | 0 |
| 4 | 1,174,004 | 1,174,301 | 297 | 0.025% | 145,454 | 2,574 | 0 |
| 8 | 587,545 | 588,143 | 598 | 0.102% | 95,150 | 1,733 | 0 |
| 16 | 305,161 | 305,714 | 553 | 0.181% | 69,934 | 1,116 | 23,394 |
| 32 | 153,223 | 153,538 | 315 | 0.206% | 57,390 | 653 | 11,613 |

P=1 does not instrument physical traffic in these stage counters.
Additional enabled stage cycles:

| Stage | P=8 | P=32 |
|---|---:|---:|
| Conv1 | 28,269 | 12,584 |
| Pool1 | 4,156 | 1,188 |
| Conv2 | 452,054 | 113,286 |
| Pool2 | 2,310 | 672 |
| Linear1 | 100,397 | 25,109 |
| Linear2 | 529 | 271 |
| Softmax | 421 | 421 |


## Standard routed comparison and rejected prototype

The retained disabled standard baseline is
`vivado/build/mnist_int8/p16/xc7a200tfbv484-2/ShengtengMiniTop/board`.
Pre-change source comparison
`git diff fce69792d4e12d96481c995906e20bfafeaaae5f HEAD -- src/main build.sbt project vivado`
was empty. The retained routed error checkpoint SHA256 was rechecked:
`f8c0fba2e148e779a4165da9bc1ba6c182fac53c840f65b6ef01319822b15ed8`.
Model JSON, Mini XDC and async Tcl hashes match the investigation's provenance.
A redundant fresh disabled synthesis was intentionally canceled (exit 137);
it contributes no fresh routed result.

All comparison runs use Vivado 2026.1 build 6511674, `ShengtengMiniTop`,
`xc7a200tfbv484-2`, production 50→100 MHz PLL/constraints, Implementation Defaults,
two worker threads and existing pre-route physical optimization. No additional
post-route `phys_opt_design -directive Explore` recovery is used.

Version 1 seeded candidates directly from incoming requests to avoid latency.
Although numerically correct and cycle-identical, it bypassed the request
register. Post-placement analysis found a 21-level traversal-address-to-mask
path (14.408 ns, −4.405 ns slack), plus a readiness-to-mask path through a
1,360-load selection signal. The fully routed result confirmed the regression.
Version 2 restores the registered input boundary and uses registered preparation
state instead of incoming readiness in the candidate data cone. The correction
changes initial latency; it does not add another unverified pipeline depth.

Matching synthesis-stage utilization (implementation can change counts):

| Resource | Disabled | Corrected enabled | Difference |
|---|---:|---:|---:|
| LUTs | 55,835 | 51,249 | −4,586 |
| Registers | 20,552 | 22,314 | +1,762 |
| BRAM tiles | 165 | 165 | 0 |
| DSPs | 280 | 280 | 0 |

Corrected synthesis completed with zero errors and zero critical warnings.

| Routed metric | Disabled standard | Rejected version 1 | Corrected version 2 |
|---|---:|---:|---:|
| WNS / TNS (ns) | −0.019 / −0.019 | −5.440 / −18,502.691 | **+0.085 / 0** |
| Hold WHS / THS (ns) | +0.058 / 0 | +0.069 / 0 | **+0.045 / 0** |
| Pulse width WPWS / TPWS (ns) | +3.870 / 0 | +3.870 / 0 | +3.870 / 0 |
| Critical data delay (ns) | 9.445 | 15.574 | 9.270 |
| Logic / routing delay (ns) | 1.568 / 7.877 | 5.223 / 10.351 | 1.659 / 7.611 |
| Logic levels | 8 LUTs | 21 (15 LUTs, 6 CARRY4) | 9 LUTs |
| LUTs | 52,572 | 49,625 | 47,945 |
| Registers | 20,792 | 22,552 | 22,554 |
| BRAM tiles | 165 | 165 | 165 |
| DSPs | 280 | 280 | 280 |
| Fully routed / routable nets | 89,680 / 89,680 | 84,830 / 84,830 | **84,357 / 84,357** |
| Routing errors | 0 | 0 | 0 |

The disabled critical path runs from `requests_3_address_3_reg[2]` to bank B6's
BRAM address. Version 1's routed worst path runs from
`stage_2/stage/windows/loadChannel_reg[1]` to `fabric/mask_28_1_reg/D`.
Its RTL, source snapshot, placed analysis and routed evidence are preserved under
`build/automatic-memory-pipeline/{attempt1-source,final-p16-rtl,p16-on}` and
`attempt1-placed-*.rpt`. The failed route's error DCP remains in its project run.
Corrected RTL/builds use separate `p16-v2-rtl/` and `p16-v2/` directories.

The corrected standard routed design meets setup, hold and pulse-width timing
at 100 MHz, with zero unconstrained internal endpoints. Routed cost is **4,627
fewer LUTs and 1,762 more registers**, with unchanged BRAM/DSP use. The critical
path has moved to existing **write arbitration**: `fabric/writeHead_reg[0]` →
`fabric/memoryA_bank_2/ram_reg/ADDRARDADDR[7]`. Delay/level comparisons above refer
to different endpoints; they are not a delay measurement of one unchanged path.
The slack-derived Fmax estimate is 1000/(10−0.085) = 100.86 MHz; only the fixed
100 MHz configuration was validated.

DRC has zero errors. Methodology, DRC and CDC rule summaries match the retained
baseline exactly. Existing findings remain: the UART input's false-pathed
`CDC-1` diagnostic, reset `LUTAR-1`, RAM/DSP pipelining advisories and configuration
voltage warnings. External RESET/UART timing exceptions remain unchanged.
This is scoped internal timing validation, not complete board/CDC signoff.
No constraints or waivers were changed to obtain the pass.

Final-source elaboration in `p16-v2-final-rtl/` produced byte-identical RTL and
pipeline metadata to the implemented `p16-v2-rtl/` inputs. SystemVerilog SHA256:
`59b03286a92e5e10cde626e570be802c95411e2cf14d3538a1d150fbf9ad941c`.
The actual standard build command was:

```bash
make fpga-build MODEL=mnist PARALLELISM=16 PIPELINING=1 \
  FPGA_RTL_DIR=build/automatic-memory-pipeline/p16-v2-rtl \
  FPGA_BUILD_ROOT=build/automatic-memory-pipeline/p16-v2
```

The standard `fpga-build` completed successfully. Its independently verified
`board/build-receipt.txt` records `pipelining=1`, `timing=PASS` and
`implementation=PASS`, and binds the model/input identity, RTL and checkpoints.
Routed checkpoint SHA256:
`4f90c70f28513a71cad156463536e48d08fae25bae58f20949059e67db541159`.
Bitstream SHA256:
`a924b2709b3297118af9004a56b8fb0d3ab3beb86fc19b1a4563208000cc239b`.
The build did not program a device.

## Limits and extensibility

Only depth zero and one registered eligibility boundary are implemented.
Functional coverage includes P=1/2/4/8/16/32 and slot depths 1/2/4/8 across the
recorded checks. Other geometries use the same selector but are not a physical
support claim. Additional circular-arbitration or physical-issue stages require
separate reservation/response alignment designs and verification before selection.

Pre-optimization candidate storage is L*S*(1+max(1,ceil(log2(capacity)))+L) bits,
plus S prepared bits. For MNIST capacity 25,088 and four slots, this is 2,052 bits
at P=16 and 6,148 at P=32; synthesis can trim unused bank bits and other state.
Actual LUT/FF costs require matching-stage implementation reports.

Pooling is sensitive to the added latency even though saturated bank throughput
is preserved. Deeper queues or other cuts need separate timing/area evidence. Write arbitration
is now the limiting path; adding more read stages alone would not address it.
The heuristic does not model congestion, physical fanout replication or exact
critical paths. Physical feedback may inform future strategy versions. P=8/32
routed validation of the corrected strategy has not been executed, and simulation
does not establish board support.
