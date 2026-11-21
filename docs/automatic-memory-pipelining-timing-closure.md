# Automatic memory/control pipelining for timing closure

The automatic pipeline improvement is implemented and numerically verified, but the primary two-target routed 100 MHz requirement remains incomplete. P16 dual reuses the proven version 5 implementation after normalized enabled board RTL equivalence; P16 scalar retains the version 6 row-classification hardware; six enabled board RTL comparisons establish equality for the reused configurations. The remaining results and limits below refer to the preserved final configurations.

## Routed comparison

Cycles are execution/inference cycles from the unchanged strict saved MNIST
integer cohort, excluding input loading and UART transport. LUT/FF counts in
this table are **post-synthesis**, including all top-level logic. Overhead is
relative to the existing enabled version 2 at the same P and port layout.

| P | DUALPORT | Pipeline version | Cycles | Overhead | LUTs (synth) | FFs (synth) | Routed WNS | Result |
|---|---|---|---|---|---|---|---|---|
| 16 | true | Existing v2 | 294677 | Baseline | 36490 | 21384 | +0.333 ns | Pass |
| 16 | true | Improved v7 | 295326 | +649 (+0.220%) | 42094 | 23492 | +0.371 ns | Pass |
| 32 | true | Existing v2 | 153468 | Baseline | 91515 | 35908 | -1.130 ns | Fail |
| 32 | true | Improved v7 | 154112 | +644 (+0.420%) | 112151 | 42123 | -0.153 ns | Fail |
| 16 | false | Existing v2 | 305714 | Baseline | 51188 | 22322 | -0.014 ns | Fail |
| 16 | false | Improved v7 | 306946 | +1232 (+0.403%) | 64867 | 25127 | +0.246 ns | Pass |

The production target is `ShengtengMiniTop`, `xc7a200tfbv484-2`, with 50 MHz
input and PLL-generated 100 MHz internal clock. All implementations use Vivado
2026.1 build 6511674, production XDC and `clocking/async_io.tcl`, the existing
implementation directives, and no additional post-route optimization. The
isolated runs limit synthesis to one thread and implementation to two; the
user's ordinary-path P32 run uses two synthesis threads. No clock, reset, pin,
CDC constraint, arithmetic operator, parameter memory, Conv cache, bank count,
lane assignment or public configuration flag changed. No device was programmed. Each slack value is one measured implementation,
not a guarantee of margin across subsequent physical runs.

## Missing boundaries and the selected architecture

Version 2 registers per-slot read eligibility, selected address and broadcast
mask. Circular oldest-slot arbitration then issues RAM reads; a pending
slot/mask accompanies each synchronous RAM return. Arrival bits assemble each
reserved response. FIFO-head completion feeds consumers combinationally.
The original P16 dual worst path is `readHead` through response completion into
Conv2 row-cache WE: nine LUT levels, 9.005 ns (1.698 logic / 7.307 routing).

Original writes select the head, decode banks, choose port/lane priority and
select RAM address/data in one cycle. P32 dual's original worst path is
`writeHead[0]` to an activation BRAM address: eleven LUT levels, 10.464 ns
(1.534 logic / 8.930 routing), fanout 607 and 4,695 failing setup endpoints.
More registers on read eligibility alone cannot cut that write path.

Version 7 supports five explicit boundaries:

1. **Read classification:** capture either bank/duplicate-row relationships or
   per-port eligible-lane masks from the already reserved request.
2. **Read eligibility:** prepare each slot/physical port's lowest-lane address
   and complete duplicate/broadcast mask; arbitrate registered candidates.
3. **Write eligibility:** prepare each slot/port's valid, address, data, logical
   lane and last-candidate metadata from its registered packet.
4. **Write command:** select the queued head's prepared commands and register
   source slot, per-port valid/address/data/lane and final-command-group tag.
5. **Response delivery:** register the completed FIFO head's entire
   data/lane-valid/tag payload before downstream acceptance.

RAM read-response capture remains its existing synchronous boundary. Physical
bank and port identities are static vector indices. The smaller classification
format captures immutable bank identities and symmetric row-equality bits;
candidate priority selects these registered duplicate relationships. This cuts
priority → selected address → row comparison within one candidate stage.

That format's P32 one-hot selection network maps to 125,568 LUTs (93.3%) and
congests routing. At larger structural footprints, version 7 instead registers
per-slot/per-port eligible logical lanes. Initial capture reads only the
reserved request; eligibility clears only on actual RAM read issue. A candidate
excludes its currently selected mask when preparing a successor. The new
reservation starts with a zero exclusion mask, removing the shared live
`prepared` selector from its data cone. Priority and duplicate detection still
use the original selected-address comparison, now driven from port-local
registered eligibility. The immutable request remains reserved, so source
addresses and tags cannot be overwritten. No arbitration priority changes.

Both formats refill conflict successors on each physical issue edge and hold
stalled candidates. Their measured P32 traces, read traffic and inference cycles
are identical. The port-lane format uses 112,151 LUTs / 42,123 FFs: 13,417 fewer
LUTs and 556 more FFs than the row-relation P32 trial, with the same BRAM/DSPs.

## Automatic selection and metadata

For B banks, L lanes, S slots and C capacity, let b=ceil(log2(B)),
s=ceil(log2(S)), d=[B>1 and C>1]. The selector score is
d+2b+2s+[S>1]; the completion score is ceil(log2(L))+s+1.

- With pipelining enabled, multiple banks and multiple slots, score >6 selects
  read eligibility and write-command registers.
- Score >10 additionally selects write eligibility.
- Score >12 additionally selects read classification.
- Enabled multi-slot fabrics select response delivery when completion score >6.
  With write eligibility, this also registers write-completion metadata within
  the existing write stages, adding no further data-latency cycle.

The classification-selection footprint is T=L×S×B², an estimate of the one-hot
broadcast-selection terms across physical ports and reserved slots. At T≤16,384,
classification uses row relationships; above that budget it uses port-local
eligible lanes. Thus four-slot P16 scalar retains its proven row format, while
P32 dual selects the port-lane format. Eight-slot P16 also selects port lanes,
demonstrating that selection is not a hardcoded P32 rule. Metadata includes
`read_classification_format` and `estimated_classification_terms`.

These are deterministic structural estimates informed by routed evidence.
They are not measured LUT depth, an elaboration-time timing predictor, or an
implementation feedback loop. No model name or hardcoded P threshold selects
boundaries. The deeper eight-slot P8 test exercises read classification too.

At four execution slots, P16 dual selects four boundaries, with two additional
read and two write cycles. P16 scalar and P32 select all five, with three
additional read and two write cycles. Conflict service and backpressure add
variable latency. All-padding requests need no RAM/classification service; the
latency figures describe added boundaries on RAM-backed reads. Metadata version 7 records boundaries, stage count, maximum
added depth, separate read/write latency, both structural scores and the
registered-write-completion flag. RTL/build identity validates the emitted plan;
stale enabled versions and inconsistent boundary/latency combinations are rejected.
`PIPELINING=0|1` remains the complete public control.

## Physical commit, reservation and cancellation semantics

The write queue's original `remaining` mask continues to mean **not physically
committed**. An additional `unissued` mask clears on candidate-to-command
reservation; it never increments the physical commit count. Successor candidate
preparation excludes the current candidate without inserting an arbitration
grant into the payload cone. Acceptance overrides stale preparation/masks on
same-edge slot replacement. Already queued packets can follow the retiring
head without an issue bubble; newly arriving packets cannot bypass registers.
Head-only issue and lowest-logical-lane port priority are preserved.

Per-port last-candidate bits and a valid final-command-group tag travel with
their corresponding write data. RAM always accepts enabled commands, so command
registers advance every edge. The tag retires a packet on its **physical issue
edge**, never its earlier preparation/capture edge. Actual RAM enables alone
clear remaining bits and increment `committed`. The original exact assertion
against `remaining & ~written` is retained, along with additional slot, bank,
port, duplicate-commit and final-tag assertions. There is no internal RAM-ready
stall; upstream queue pressure holds reserved packets and candidates atomically.

Read credit remains attached to the original request slot until external
`response.fire`, including time spent in either classification format, RAM service and the
registered output. Stalled data, masks and tags hold together. A completed next
head may replace a consumed output on the same edge, and the retired slot can
be reaccepted; new requests cannot bypass preparation or response registers.
Padding and in-order external delivery are preserved. Consumers still advance
from handshakes, without fixed delays or changes to Conv snapshots/cache layout.

Reservations fence both buffers until physical writes and all read responses
drain. Classification/preparation metadata is subordinate to the reserved slot;
stale metadata after retirement is not an outstanding command. Reset/restart
gates RAM enables and response-valid immediately and clears reservation and
pipeline validity. No ownership change can precede the physical commit barrier.

## Functional evidence and disabled hardware

The unchanged reference manifest is
`verification/vectors/mnist_int8/reference.json`, SHA-256
`7897173514b53bc8fe9b2d023fd8171d83ea332c8d384298a0eaef4acc60985c`.
Precision is Requantize 32 / Softmax 24; references are integer, strict, batch
one, with one saved vector. Matching parameters, model and manifest are retained.
These are sampled numerical comparisons, not exhaustive equivalence or UART/
physical-board inference. No references were regenerated.

Production Scala compilation and the version 7 planner/dispatcher/execution/Conv regression pass (101 tests). The final affected-memory runs pass at P32 dual/scalar and the eight-slot P16 port-eligibility / P8 row-classification cases. The earlier complete version 5 memory regression passes all 90 cases across P1/2/4/8/16/32 and both port layouts. Version 7 passes the strict saved P32 dual model. P1/P2/P4 scalar, P4 dual and both P16 layouts reuse the version 6 saved-reference results after enabled board RTL equality; these are not new numerical runs. Exact final execution/transaction cycles: P16 dual=true: 295326/295388; P32 dual=true: 154112/154151; P16 dual=false: 306946/307009.

| P | DUALPORT | Execution cycles | Tensor transaction cycles | Result |
|---|---|---|---|---|
| 1 | false | 4701000 | 4701797 | Integer-exact pass |
| 2 | false | 2351700 | 2352108 | Integer-exact pass |
| 4 | false | 1174308 | 1174517 | Integer-exact pass |
| 4 | true | 1174080 | 1174289 | Integer-exact pass |
| 16 | false | 306946 | 307009 | Integer-exact pass |
| 16 | true | 295326 | 295388 | Integer-exact pass |
| 32 | true | 154112 | 154151 | Integer-exact pass (v7) |

Tensor transaction cycles include input/output handshakes and the first-vector setup clock; they exclude UART serialization. Execution cycles come from the inference counter.

The memory scoreboard checks every physical address/data write against FIFO-head
ownership and lowest enabled lane per port, as well as exact commit counts.
Checks cover sparse and duplicate/broadcast reads, all-padding requests, bank
conflicts, full reservations, response stalls, consecutive physical writes,
simultaneous retirement/acceptance, reset/restart with pending state and buffer
ownership after complete drain. Sparse write tests use uneven port occupancy,
conflicting addresses, holes in logical masks and queue wrap/refill. Expected
assertion failures in invalid-transaction tests are successful negative tests.

All fifteen version 7 disabled RTL comparisons equal the original version 2 hardware: standalone memory P1/2/4/8/16/32 scalar and P2/4/8/16/32 dual, and integrated MNIST ModelTop P1/4/16/32 with scalar banks. Normalization removes comments and assertion source-line numbers only; register/reset/transaction logic and assertion expressions/messages remain compared. Version 3/4/5/6 comparisons are preserved too. Six enabled board comparisons against version 6 also pass. P16 scalar therefore reuses its +0.246 ns version 6 route; P16 dual reuses the +0.371 ns version 5 route through the preserved version 6 equality proof. The four lower-P model configurations retain identical board datapaths.

All 87 focused Python identity/Make/Vivado/FPGA-verification tests pass with the
final schema. The earlier broad Python run ran 208 cases: 207 passed and an
unchanged clean-path override case timed out at 30 seconds for literal
`$(shell false)` overrides. Earlier missing NumPy/PyYAML interpreter failures are
also retained. No dependency was installed, assertion relaxed or compatibility
mode enabled. Existing native-toolchain flags and offline caches are recorded
in `sbt-local.sh`; these affect host compilation, not generated hardware.

## Execution cost, stalls and throughput

### P16 dual=true

| Stage | v2 cycles | v7 cycles | Increase | v2 / v7 read stalls | v2 / v7 write stalls | Physical reads (both) |
|---|---|---|---|---|---|---|
| Conv1 | 14205 | 14235 | 30 | 0 / 0 | 0 / 0 | 784 |
| Pool1 | 2196 | 2590 | 394 | 614 / 1005 | 0 / 0 | 25088 |
| Conv2 | 226182 | 226200 | 18 | 0 / 0 | 0 / 0 | 6272 |
| Pool2 | 1190 | 1388 | 198 | 390 / 585 | 0 / 0 | 12544 |
| Linear1 | 50205 | 50208 | 3 | 0 / 2 | 0 / 0 | 50176 |
| Linear2 | 271 | 274 | 3 | 0 / 2 | 0 / 0 | 256 |
| Softmax | 421 | 424 | 3 | 0 / 2 | 0 / 0 | 30 |

### P32 dual=true

| Stage | v2 cycles | v7 cycles | Increase | v2 / v7 read stalls | v2 / v7 write stalls | Physical reads (both) |
|---|---|---|---|---|---|---|
| Conv1 | 12584 | 12590 | 6 | 0 / 0 | 11613 / 11619 | 784 |
| Pool1 | 1188 | 1582 | 394 | 390 / 780 | 0 / 0 | 25088 |
| Conv2 | 113286 | 113320 | 34 | 0 / 0 | 0 / 0 | 6272 |
| Pool2 | 602 | 800 | 198 | 194 / 388 | 0 / 0 | 12544 |
| Linear1 | 25109 | 25113 | 4 | 0 / 5 | 0 / 0 | 25088 |
| Linear2 | 271 | 275 | 4 | 0 / 5 | 0 / 0 | 128 |
| Softmax | 421 | 425 | 4 | 0 / 5 | 0 / 0 | 30 |

### P16 dual=false

| Stage | v2 cycles | v7 cycles | Increase | v2 / v7 read stalls | v2 / v7 write stalls | Physical reads (both) |
|---|---|---|---|---|---|---|
| Conv1 | 25130 | 25136 | 6 | 0 / 0 | 23394 / 23398 | 784 |
| Pool1 | 2308 | 3094 | 786 | 726 / 1508 | 0 / 0 | 25088 |
| Conv2 | 226182 | 226216 | 34 | 0 / 0 | 0 / 0 | 6272 |
| Pool2 | 1190 | 1584 | 394 | 390 / 780 | 0 / 0 | 12544 |
| Linear1 | 50205 | 50209 | 4 | 0 / 5 | 0 / 0 | 25088 |
| Linear2 | 271 | 275 | 4 | 0 / 5 | 0 / 0 | 128 |
| Softmax | 421 | 425 | 4 | 0 / 5 | 0 / 0 | 30 |

There are seven transition cycles beyond each seven-stage sum. Physical read
counts and parameter traffic remain exact. The following counters cover actual
memory operations and reservation lifetimes. Stage order is Conv1, Pool1, Conv2,
Pool2, Linear1, Linear2, Softmax. Peak slots include the response delivery
register; drain is final accepted write to memory completion, including commit
and final bookkeeping. Input-loading traffic is excluded from stage aggregates.
All diagnostic counters disappear with profiling disabled.

| Configuration | Peak read slots | Peak write slots | Final-write drain cycles | Stage reads/cycle | Stage writes/cycle |
|---|---|---|---|---|---|
| P16 dual=true | 2,4,4,4,4,4,4 | 2,1,1,1,1,1,1 | 11,4,7,4,4,4,4 | 95150/295326 = 0.3222 | 47188/295326 = 0.1598 |
| P32 dual=true | 1,4,4,4,4,4,4 | 4,1,1,1,1,1,1 | 65,4,7,4,4,4,4 | 69934/154112 = 0.4538 | 47188/154112 = 0.3062 |
| P16 dual=false | 2,4,4,4,4,4,4 | 4,1,1,1,1,1,1 | 65,4,7,4,4,4,4 | 69934/306946 = 0.2278 | 47188/306946 = 0.1537 |

Measured saturated protocol traffic (P32 scalar is simulation only):

| P | Dual | Write packets | Total cycles | Physical writes | Consecutive issue cycles |
|---|---|---|---|---|---|
| 32 | true | 16 | 20 | 512 | 16 |
| 32 | false | 16 | 20 | 512 | 16 |

| P | Dual | Read responses | Total cycles | Physical reads | Issue span | Issue cycles |
|---|---|---|---|---|---|---|
| 32 | true | 32 | 52 | 1024 | 46 | 32 |
| 32 | false | 32 | 52 | 1024 | 46 | 32 |

Version 5 measured these same 32-response bursts in 44 cycles (39-cycle issue span); final classification adds eight cycles, with a 46-cycle issue span. Four request reservations retain their credit through delivery/classification. The steady credit bound changes from four transactions per five cycles to four per six, a 16.7% reduction in peak transaction rate. This is a real throughput cost beyond initial fill/drain. P16 dual retains the version 5 response path and its 44-cycle result by RTL equivalence. The write pipeline preserves consecutive physical issue across queued packet boundaries.

The preserved version 3 disabled model comparisons at P16/P32 dual are 294,210 / 153,153
inference cycles respectively. Disabled RTL equivalence establishes that the
new implementation has no added disabled register latency, stalls or logic;
its changed pipeline metadata is outside the hardware datapath.

## Physical resources, timing and remaining paths

| Configuration | Synth / routed LUT | Synth / routed FF | BRAM / DSP | WNS / TNS (failing endpoints) | WHS / THS | WPWS / TPWS | Unconstrained internal |
|---|---|---|---|---|---|---|---|
| P16 dual=true | 42094 / 38375 | 23492 / 23732 | 164.5 / 280 | +0.371 / 0.000 (0) | +0.046 / 0.000 | +3.870 / 0.000 | 0 |
| P32 dual=true | 112151 / 108040 | 42123 / 42541 | 196 / 520 | -0.153 / -3.343 (61) | +0.047 / 0.000 | +3.870 / 0.000 | 0 |
| P16 dual=false | 64867 / 61474 | 25127 / 25458 | 164.5 / 280 | +0.246 / 0.000 (0) | +0.047 / 0.000 | +3.870 / 0.000 | 0 |

- P16 dual=true: synthesis: LUT +5604 (+15.36%), FF +2108 (+9.86%); routed: LUT +5592 (+17.06%), FF +2108 (+9.75%). BRAM and DSP counts are unchanged.
- P32 dual=true: synthesis: LUT +20636 (+22.55%), FF +6215 (+17.31%); routed: LUT +20787 (+23.82%), FF +6138 (+16.86%). BRAM and DSP counts are unchanged.
- P16 dual=false: synthesis: LUT +13679 (+26.72%), FF +2805 (+12.57%); routed: LUT +13672 (+28.60%), FF +2896 (+12.84%). BRAM and DSP counts are unchanged.

These are post-route checks of the same final design, not synthesis estimates.
All reported successful builds also fit the device, fully route with zero
routing errors, and have zero unconstrained internal endpoints. Production
RESET and asynchronous UART exceptions remain explicit: `check_timing` lists
RESET without input delay and the UART boundary false paths. No exception was
added. The existing UART `CDC-1` first-synchronizer finding and reset `CDC-9`,
`LUTAR-1` reset warning, unmerged BRAM output-register warnings and any listed
control-set advisory remain in the reports. This work does not establish a new
board-wide CDC signoff or waive these findings; all new state uses the existing
100 MHz domain.

- **P16 dual=true:** `design_/network/executor/banked/stage_0/stage/windows/scan_reg[0]/C` → `design_/network/executor/banked/fabric/needed_3_9_reg/D`; 11  (CARRY4=3 LUT2=1 LUT3=1 LUT5=1 LUT6=5); 9.567ns  (logic 3.242ns (33.886%)  route 6.325ns (66.114%)). Maximum listed data-net fanout 20. Slack-derived Fmax estimate 103.85 MHz; the implemented clock remains 100 MHz. See `trial3/p16-dualtrue-pipeline1/route-analysis/` for all ten setup/hold paths and routing/congestion reports.

- **P32 dual=true:** `design_/network/executor/banked/stage_4/stage/lane_29/requant/roundUpReg_reg/C` → `design_/network/executor/banked/stage_4/stage/results_29/ram_data_reg_0_1_6_7/DP/I`; 10  (CARRY4=7 LUT2=2 LUT3=1); 9.183ns  (logic 2.623ns (28.564%)  route 6.560ns (71.436%)). Maximum listed data-net fanout 8. Slack-derived Fmax estimate 98.49 MHz; the implemented clock remains 100 MHz. See `trial5/p32-dualtrue-pipeline1/route-analysis/` for all ten setup/hold paths and routing/congestion reports.

- **P16 dual=false:** `design_/network/executor/banked/state_reg[2]/C` → `design_/network/executor/banked/fabric/results_0_1_reg[1]/R`; 7  (LUT2=1 LUT4=2 LUT5=1 LUT6=3); 9.172ns  (logic 1.341ns (14.621%)  route 7.831ns (85.379%)). Maximum listed data-net fanout 274. Slack-derived Fmax estimate 102.52 MHz; the implemented clock remains 100 MHz. See `trial4/p16-dualfalse-pipeline1/route-analysis/` for all ten setup/hold paths and routing/congestion reports.

| Configuration | Fully routed / routable nets | Route errors | Worst-path data fanout | Congestion diagnostics |
|---|---|---|---|---|
| P16 dual=true | 76396/76396 | 0 | 20 | no final-placer window above level 5; no reported global window |
| P32 dual=true | 173421/173421 | 0 | 8 | final-placer East global level 5, 106% demand/capacity (P32); initial global West level 5, 14.430% tiles |
| P16 dual=false | 101737/101737 | 0 | 274 | no final-placer window above level 5; initial global West level 5, 2.106% tiles |

Congestion diagnostics retain final-placer and initial-router estimates; they are not a new post-route optimization. Full routing and zero errors are checked on the final routed checkpoint.

### Residual P32 failure and stopping point

Version 7 improves P32 WNS by 0.977 ns versus version 2 and reduces setup
failures from 4,695 to 61, but still fails the primary acceptance criterion.
The standard build exits 2 at its timing gate; it is not a successful bitstream
build. Its canonical post-route timing report (-0.153 ns / -3.343 ns) and
read-only checkpoint inspection agree. The router's earlier -0.146 ns estimate
is not the final result.

The worst path is now inside the unchanged Linear1 lane 29 Requantize output:
`operators/Requantize.scala` performs rounding and saturation from `roundUpReg`,
then `generator/BankedExecutionStage.scala` captures the result in its existing
two-entry lane queue. Its maximum listed data-net fanout is only eight; the last
fanout-two net alone takes 4.409 ns to reach distributed result RAM. This is a
different problem from the original fanout-607 write-head address path.

The targeted `writeHead` → activation-BRAM-address query now reports no timing
paths across that register boundary (`write_head_bram_paths.rpt`).

The next path is activation BRAM B1 return to fabric slot 1/lane 9 result data:
WNS -0.145 ns, four LUT levels, 10.071 ns (2.545 logic / 7.526 routing),
including a fanout-64 net taking 5.354 ns. Additional top-ten violations include
Conv snapshot/cache-to-MAC paths (-0.135 and -0.118 ns), other Requantize/result
queues, and BRAM-return/result assembly. The -0.135 ns Conv path has only one
LUT and 94.4% routing delay. These reports do not support claiming that another
write-head register alone would close the design.

All 173,421 P32 routable nets route with zero errors. Nevertheless, mapped LUT
utilization is 83.32%, and congestion remains substantial: final placer East
global level 5 reaches 106% demand/capacity; initial router West global level 5
covers 14.430% of tiles and West short level 6 covers 21.174%. These are placer/
initial-router diagnostics retained in the routed checkpoint, not new final
congestion measurements. Physical placement/routing limits persist inside
registered stages and in unchanged compute/cache paths. After five bounded
pipeline patterns (versions 3–7), this investigation stops with both P16 layouts
passing and P32 explicitly incomplete. No compute/cache redesign, independent
arbitration optimization, constraint change or implementation-strategy change
was used to conceal that limit.

The routed P32 DRC summary has warnings CFGBVS-1 (1), CHECK-3 (1), DPIP-1 (70),
DPOP-1 (414), DPOP-2 (308), and REQP-1840 (20); no DRC errors are listed.
CHECK-3 means REQP-1840 reporting reached its limit, so 20 is not a claim of a
complete violation count. Methodology reports LUTAR-1 (1), SYNTH-6 (298),
ULMTCS-1 (1), and RTGT-1 (25). The retained P16 scalar methodology also lists
SYNTH-16 address-collision warnings (32). These findings remain visible; no
waivers were added. CDC-1 is the existing false-pathed external UART RX to
`rxMeta`; CDC-9 identifies the existing two-flop reset synchronizer. There are
no production bus-skew constraints requiring a separate bus-skew acceptance
check. Successful P16 timing here describes routed synchronous timing under
the existing production boundary/exception policy, not new board-wide CDC or
configuration-voltage signoff.

## Retained alternatives and reproduction

| Trial | Configuration | Synth LUT | Synth FF | WNS ns | TNS ns | Failing setup | Result |
|---|---|---|---|---|---|---|---|
| trial1-profiled | p16-dualtrue-pipeline1 | 37323 | 21911 | -0.529 | -34.422 | 201 | Fail |
| trial1-profiled | p32-dualtrue-pipeline1 | 90607 | 36979 | -4.505 | -26212.266 | 27191 | Fail |
| trial2 | p16-dualtrue-pipeline1 | 42425 | 23538 | +0.014 | 0.000 | 0 | Pass |
| trial2 | p32-dualtrue-pipeline1 | 113798 | 40240 | -3.140 | -13441.549 | 16726 | Fail |
| trial3 | p16-dualfalse-pipeline1 | 60959 | 24378 | +0.175 | 0.000 | 0 | Pass |
| trial3 | p16-dualtrue-pipeline1 | 42094 | 23492 | +0.371 | 0.000 | 0 | Pass |
| trial3 | p32-dualtrue-pipeline1 | 112915 | 40090 | -0.324 | -8.633 | 89 | Fail |
| trial4 | p16-dualfalse-pipeline1 | 64867 | 25127 | +0.246 | 0.000 | 0 | Pass |
| trial4 | p32-dualtrue-pipeline1 | 125568 | 41567 | -0.411 | -28.529 | 255 | Fail |

Version 3's registered physical commands cut the original write-head-to-BRAM
path, but exposed command/completion/head-lookahead feedback into the next
command. Version 4 separates per-slot write priority/payload preparation from
head selection, but its thin P16 margin and P32 feedback failure motivate the
registered completion tag in version 5. Version 5 passes both P16 layouts but
exposes the read-candidate broadcast-mask path at P32. Version 6 adds registered row classification, passing P16 scalar at +0.246 ns
but its dense P32 implementation still fails at -0.411 ns / -28.529 ns (255 endpoints). Version 7 retains that P16 format
and uses the smaller port-eligibility entry when selection footprint exceeds
the measured budget. These bounded patterns remain internal
experiments; there are no manual stage/depth flags.

Evidence root: `build/automatic-memory-timing-closure-20261107/`.
Original version 2 reports are in `build/activation-memory-lut-scaling-20261106/`;
the starting revision is `f6d2ebd362e358c5a507688dd3a10e114cd41625`.
Each trial retains frozen source workspaces, source/input hashes, generated RTL,
simulator outputs, exact commands, logs, reports and available DCPs. Successful
standard builds also retain their bitstreams without programming. Failed standard
builds exit 2 and retain timing-failed routed checkpoints for read-only inspection.

`functional-results.json` and `physical-results.json` collect actual reports;
`disabled-rtl-v7-comparison.json` records the disabled proof. The user's ordinary
P32 version 5 RTL/reports are preserved under `user-p32-v5-20261108/`; its SV is
byte-identical to the isolated version 5 build. Its −0.324 ns report is therefore
part of the version 5 evidence, not a validation of the later version 7 source.

Build commands use the ordinary root `make fpga-build MODEL=mnist PARALLELISM=P
DUALPORT=true|false PIPELINING=1`, with isolated RTL/build directory overrides
and the existing installed/offline toolchain. The Scala regression command was `compile` followed by `testOnly
memory.MemoryPipeliningSpec generator.BankedReadDispatcherSpec
model.ParallelExecutionSpec model.ParallelConvSpec`, using Verilator and enabled
pipelining. Targeted `memory.BankedActivationMemorySpec` invocations and strict
`top.ModelTopTest` commands are retained with their logs/exit codes. The final
regression log is `trial5-regression.log`; memory logs are
`trial5-first-protocol.log` and `trial5-scalar-protocol.log`; Python evidence is
`trial5-python-focused.log`. The final source/hash and gate audit is
`final-integrity-v7.json`.

The build workers gate physical
builds on successful strict numerical and protocol/reset checks. `inspect-route.tcl`
only reads the routed checkpoint and reports paths, route status and congestion;
it performs no optimization or constraint changes. Protected model/reference/
constraint hashes are checked against the starting snapshot. The pre-existing
untracked write-path report and unrelated experiments are preserved. No commit,
push, SRAM programming or flash programming was performed.
