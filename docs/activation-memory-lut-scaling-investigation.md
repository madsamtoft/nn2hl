# Global activation-memory LUT scaling and dual-port architecture

Investigation started 2026-11-06. Production source, interfaces, pipelines,
arbitration, constraints, artifacts and saved references are unchanged. Evidence
is isolated under [build/activation-memory-lut-scaling-20261106](../build/activation-memory-lut-scaling-20261106/).
Benchmark results below distinguish source declarations, lowered RTL, synthesis
and routing. Dashes denote unavailable measurements, not estimates.

## 1. Executive summary

The fabric's growth comes from an almost fully connected **port × slot × lane**
read-preparation network, broadcast metadata and response reconstruction, together
with per-slot pairwise write-conflict checks. Production has **four** slots, so
these principal structures grow quadratically with P. The constructor's default
`max(4,2P)` is overridden by `BankedModelExecutor`; using that default would
incorrectly describe this production circuit as having cubic preparation state.

`DUALPORT=true` halves physical array count, doubles array depth and statically
halves the eligible lanes of each port. **It retains P port arbiters and 4P
port/slot candidates**, P-wide transactions and four reservations. It is neither
a P/2-requester fabric nor an unrestricted two-port crossbar. Opposite lane
halves cannot share one read broadcast, and a lane cannot use its bank's other
port. These restrictions remove constants from the generated logic but change
conflict/broadcast performance.

The unchanged strict MNIST vector passes dual-port simulation at P16 and P32
with pipelining enabled, and P16 disabled. Enabled cycles are **294,677 at P16**
and **153,468 at P32**, versus verified Phase B scalar baselines of 305,714 and
153,538. At P16 Conv1's measured write stalls disappear; Linear physical reads
increase because broadcasts split at the lane-half boundary. This is numerical
and cycle evidence for one saved vector, not physical inference or exhaustive
functional equivalence.

The preserved scalar P16 checkpoint gives concrete area attribution: 16,195 LUT
cell instances feed read preparation, 6,439 feed response assembly, and 5,176
feed physical RAM command inputs. These are **overlapping combinational cones**,
not additive Slice LUT utilization. Read preparation and response reconstruction
are stronger first targets than reducing storage array count alone.

P16 dual-port synthesis reduces total LUTs from 51,188 to **36,490 (−28.7%)**
and fabric LUTs from 29,042 to **14,335 (−50.6%)**, with unchanged BRAM tiles
and DSPs. Its standard routed result meets 100 MHz setup, hold and pulse-width
checks: **WNS +0.333 ns, WHS +0.039 ns, TNS/THS zero**. At P32 dual mode
reduces total LUTs to **91,515 (−35.1%)**, fabric LUTs to **55,911 (−46.9%)**,
and BRAM by 16 tiles. P32 now fits nominal synthesis capacity, justifying its
standard implementation. Fresh scalar P16 routing misses setup by **0.014 ns**,
while dual P16 passes; the matched WNS difference is **+0.347 ns**. P32 dual
fully routes but **fails 100 MHz setup: WNS −1.130 ns, TNS −1,389.039 ns**.
Hold and pulse width pass. Its worst path remains write-head-to-BRAM selection,
with 85.3% routing delay. The strongest immediate timing experiment is localized
write selection/address delivery; read address/mask preparation remains the
largest area target. P64 fit and physical inference remain unverified.

## 2. Source and benchmark identity

The checkout starts at `4065840ba49dcb3611a1741fe2476deafb4d7c62` with a clean
tracked working tree. The [identity audit](../build/activation-memory-lut-scaling-20261106/identity-audit.json)
checks **67 production-source hashes and 46 MNIST artifact/reference hashes**
against Phase B: zero missing files and zero mismatches. It independently
recomputes each preserved project's content signature from settings and input
hashes, including the XDC, production async Tcl, RTL and parameter partitions.
P16/on, P32/on, P32/off and P64/on signatures all match. RTL hashes and model/
parameter hashes also match their saved identities. This supports reuse of the
scalar synthesis baselines; it does not make older routed results comparable.

Common configuration is `mnist_int8`, capacity C=25,088, stored width D=8,
address width A=15, tag width T=8, S=4 slots, requantize/Softmax precision 32/24,
`ShengtengMiniTop`, `xc7a200tfbv484-2`, 50 MHz board input and PLL-generated
100 MHz internal clock. Vivado is 2026.1, SW build 6511674. Supervisor/implementation
threads are two; synthesis threads are one. Existing synthesis/implementation
directives, pre-route physical optimization and production constraints apply.
No additional post-route recovery is authorized or used.

The strict manifest SHA256 is
`7897173514b53bc8fe9b2d023fd8171d83ea332c8d384298a0eaef4acc60985c`.
The [reference preflight](../build/activation-memory-lut-scaling-20261106/reference-preflight.json)
validates the existing cohort without generating vectors. Model JSON SHA256 is
`ee306c69068eada16c7e2cff92a601be69b2b888ecfa9434c7339c8387fb1a28`.

The five supplied background documents were inspected. Their roles differ:

* [Automatic pipelining](automatic-memory-pipelining.md) explains version 2 and
  historical P16 routing; its routed source/cohort precedes Phase B.
* [Scaling](automatic-memory-pipelining-scaling.md) records old synthesis blockers,
  not today's P32/P64 mapped resources.
* [Architecture investigation](adaptive-parallelism-architecture-investigation.md)
  separates global packet width, compute assignment and local Conv storage.
* [Depth-one fix](conv-depth-one-storage-fix.md) resolves the local Conv cache
  template; that cache is separate from global activation RAM.
* [Phase B](adaptive-parallelism-phase-b.md) supplies the content-matched current
  scalar synthesis/cycle controls. It leaves the global fabric unchanged.

## 3. Current scalar and dual-port architectures

Source authority: [BankedActivationMemory](../src/main/scala/memory/BankedActivationMemory.scala),
[ActivationBank](../src/main/scala/memory/ActivationBank.scala),
[BankedActivationIO](../src/main/scala/memory/BankedActivationIO.scala),
[DualPortRAM](../src/main/scala/memory/DualPortRAM.scala),
[RamTdpWf.v](../src/main/resources/RamTdpWf.v), and
[MemoryPipelining](../src/main/scala/config/MemoryPipelining.scala).

| Quantity / contract | Scalar banks | Dual-port banks |
|---|---|---|
| Logical requester positions per transaction | P | P |
| Arrays per buffer / both buffers | P / 2P | P/2 / P |
| Array depth for this model | C/P | 2C/P |
| Storage capacity, both buffers | 2CD=401,408 bits | Same |
| Physical array interface | One synchronous read and one write port; ownership excludes concurrent read/write of that array | Two independently enabled synchronous read/write ports sharing one array |
| Active source read issue engines | P | P |
| Concurrent destination write issue engines | P | P |
| Eligible lanes of one issue engine | All P | Its fixed P/2-lane half |
| Port/slot candidates | SP=4P | SP=4P |
| Reserved reads, including responses stalled by consumer | S=4 | S=4 |
| Queued write packets | S=4 | S=4 |
| Read-response ordering | FIFO by accepted transaction | Same |
| Read bank/port service | Oldest eligible slot; lowest eligible lane within slot | Same, separately for each restricted port |
| Write service | Head packet only, lowest remaining lane per bank | Head packet only, lowest remaining lane per restricted port |

For arbitrary C, bank b has `floor((C-1-b)/B)+1` words if b<C, otherwise
zero logical words with one inaccessible implementation row. Banking is address
low bits, row is a shift; there is no runtime division. This model divides
exactly at all requested P values.

For dual mode define B=P/2. The actual port number is
`2*(address mod B) + floor(lane/B)`. A lane l<B can use only port A of its
address-selected array; a lane l>=B can use only port B. For P16, logical lanes
0–7 use A and 8–15 use B of any of eight arrays. Lane l does **not** have a
dedicated array, and is not dynamically steerable between the two ports.

Each buffer has P address/data access positions in dual mode (2B), but only
the source buffer reads and destination buffer writes. Counting both buffers'
physical interfaces as 2P simultaneous read bandwidth would be incorrect.
Initial loading writes A. Stage completion swaps whole-buffer ownership only
after all physical writes commit and all accepted reads are delivered.

### Read lifetime and pipeline boundaries

Acceptance reserves a slot and captures P addresses, masks, padding and tag.
`needed` tracks unissued enabled lanes; disabled/padding lanes start `arrived`.
Four reserved slots remain occupied through final response consumption. A full
queue can accept as its oldest response retires, preserving identity on wrap.

With `PIPELINING=1`, each port/slot prepares a registered valid bit, full-width
selected address and P-bit duplicate mask from **registered requests**. Lowest
eligible lane wins; all eligible lanes with the same row join its mask. Preparing
the next candidate excludes the current mask. Candidates refill on consumption
and hold when another slot wins; they are not overwritten by downstream stalls.
Per-slot `prepared` state prevents issue before preparation. There is one added
boundary, not a new stage for each increase in P.

The subsequent P circular oldest-slot arbiters select among S candidates, using
two priority encoders and a wrap mux. There is no round-robin lane fairness:
lane priority is fixed within a finite transaction. Different ports may service
different slots out of order. Global delivery remains ordered, so an incomplete
oldest slot or stalled consumer can retain all reservations.

Physical issue registers pending valid, slot index, P-bit broadcast mask and
source-buffer identity. Synchronous RAM data arrives one cycle later. Scalar
`readValid` qualifies the physical response for assertions; dual mode uses the
same delayed issue contract with the write-first resource's enabled output.
The ping-pong ownership rules exclude mixed read/write collisions. Reset/restart
cancels reservations, candidates, pending validity and ownership, without clearing
RAM contents or requiring reset values on payload data.

### Writes, completion and responses

Only the head write packet participates in P priority selectors. One-hot lane
selection drives address/data muxes and physical commit masks. `remaining` clears
only committed lanes. Enqueue count and commit count are distinct, and `last`
must match the configured tensor's accepted element count.

To determine whether the head can retire and admit another packet immediately,
the source evaluates pairwise bank conflicts **for every slot**, before dynamic
head selection. Scalar conflict means equal bank among two remaining lanes;
dual conflict also requires equal lane half. Opposite halves can write different
rows in one array simultaneously. Same-address enabled writes are prohibited,
including across transactions with verification enabled; two-port capability
does not make such collisions legal.

For each `(slot,lane)`, `issued` reduces over P grants. `returned` separately
tests all P pending slot IDs/masks and muxes P physical data values into the
logical result. `arrived` reduces across lanes at the FIFO head. A response holds
data, lane mask and tag stable under backpressure. There is no additional
response FIFO: the reservation's result storage is the response queue. Completion
waits for writes to retire, exact committed/enqueued length, and zero outstanding
reads; acceptance alone never establishes tensor completion.

## 4. Source-level complexity and structural counts

All tables use production S=4 and A=15. Counts are source sites or bits, not
FPGA gates. For dual mode “eligible” excludes compile-time false lane-half terms;
declared P-wide vectors still exist before constant propagation.

### Scalar banks

| Structure | Expression | P8 | P16 | P32 | P64 |
|---|---|---:|---:|---:|---:|
| Banks per buffer (both buffers) | P (2P) | 8 (16) | 16 (32) | 32 (64) | 64 (128) |
| Depth per bank | C/P | 3,136 | 1,568 | 784 | 392 |
| Read port/slot arbitration candidates | SP | 32 | 64 | 128 | 256 |
| Read bank/lane matching sites | SP² | 256 | 1,024 | 4,096 | 16,384 |
| Write bank/lane matching sites | P² | 64 | 256 | 1,024 | 4,096 |
| Write-conflict pair sites across slots | S·P(P−1)/2 | 112 | 480 | 1,984 | 8,064 |
| Candidate broadcast-mask bits | SP² | 256 | 1,024 | 4,096 | 16,384 |
| Pending broadcast-mask bits | P² | 64 | 256 | 1,024 | 4,096 |
| Candidate pipeline metadata bits, including prepared | S+SP(1+A+P) | 772 | 2,052 | 6,148 | 20,484 |
| Response-selection alternatives across slot/lane | SP² | 256 | 1,024 | 4,096 | 16,384 |

### Dual-port banks

| Structure | Expression | P8 | P16 | P32 | P64 |
|---|---|---:|---:|---:|---:|
| Banks per buffer (both buffers) | P/2 (P) | 4 (8) | 8 (16) | 16 (32) | 32 (64) |
| Depth per bank | 2C/P | 6,272 | 3,136 | 1,568 | 784 |
| Read port/slot arbitration candidates | SP, unchanged | 32 | 64 | 128 | 256 |
| Read bank/lane sites, declared / eligible | SP² / SP²/2 | 256 / 128 | 1,024 / 512 | 4,096 / 2,048 | 16,384 / 8,192 |
| Write bank/lane sites, declared / eligible | P² / P²/2 | 64 / 32 | 256 / 128 | 1,024 / 512 | 4,096 / 2,048 |
| Write-conflict sites, declared / eligible | S·P(P−1)/2 / S·P(P−2)/4 | 112 / 48 | 480 / 224 | 1,984 / 960 | 8,064 / 3,968 |
| Candidate mask bits, declared / eligible | SP² / SP²/2 | 256 / 128 | 1,024 / 512 | 4,096 / 2,048 | 16,384 / 8,192 |
| Pending mask bits, declared / eligible | P² / P²/2 | 64 / 32 | 256 / 128 | 1,024 / 512 | 4,096 / 2,048 |
| Pipeline metadata bits, declared | S+SP(1+A+P) | 772 | 2,052 | 6,148 | 20,484 |
| Pipeline bits after removing constant half-masks only | S+SP(1+A+P/2) | 644 | 1,540 | 4,100 | 12,292 |
| Response alternatives, declared / eligible | SP² / SP²/2 | 256 / 128 | 1,024 / 512 | 4,096 / 2,048 | 16,384 / 8,192 |

The numeric counts and formulas are also in
[structural-counts.json](../build/activation-memory-lut-scaling-20261106/structural-counts.json).
One response alternative selects D data bits, so its mux cost is not a one-bit
count. Slot selection similarly multiplexes A address bits and P mask bits.

### Where replication occurs

* **Read preparation:** SP lane-priority encoders, SP A-bit address muxes, and
  SP² row-equality/mask sites when pipelined. Decode is mostly wiring plus
  equality of low address bits. Equal address-to-bank predicates appear in
  both read and write paths; methods/loops do not promise physical sharing.
  Circular priority has P S-way selectors and SP head-relative tests, followed
  by P address and mask muxes. Fixed S makes these linear or quadratic in P.
* **Duplicate handling:** pipelining compares each eligible row with a selected
  row separately for each port/slot. No global coalescer deduplicates across
  slots or across dual lane halves. With pipelining disabled, the source shares
  S·P(P−1)/2 symmetric row equalities across banks but expands SP³ selected-lane
  duplicate reduction terms (2,048 / 16,384 / 131,072 / 1,048,576). After static
  dual-half restrictions, live product terms are SP³/4. These counts explain
  elaboration/selection pressure; neither predicts mapped LUTs.
  The `equalRows` sharing comment applies to the disabled branch: enabled
  preparation sets that table empty and compares rows against each port/slot's
  selected address instead. Reusing the disabled expression wholesale would
  reintroduce its large duplicate-reduction network.
* **Write conflicts:** the head's P priority/data/address muxes coexist with
  S·P(P−1)/2 per-slot completion comparisons. Conflict tests use log2(B) bank
  bits; they are not full-address comparators. The extra P(P−1)/2 full-address
  equalities are invalid-write assertions, not retained production FPGA logic.
  Register-file head selection and queue acceptance contribute separately.
* **Response reconstruction:** both issue accounting and returned-data selection
  expand SP² terms. Pending slot comparisons are repeated in lane expressions;
  synthesis may share them. Opposite-half zero masks remove half the dual terms.
  Returned data still routes to SP result positions and the response is a
  P-wide dynamic head read. At fixed S this is quadratic, not cubic.

### Declared, lowered and mapped state

The request bundle declares enable/padding fields even though later logic only
uses captured address, laneValid and tag. The write bundle's captured enable is
also unused after initializing `remaining`. Lowering removes **40P bits** of
these unused fields in the observed circuits. Dual mode additionally removes
`(S+1)P²/2` candidate/pending mask bits. Enabled scalar candidate bank-address
bits can disappear later during synthesis because only row bits reach RAM.

For this exact geometry, fabric-parent source register bits are
`5P²+308P+114`, excluding RAM arrays and child-bank registers. The components are
S read bundles + needed/arrived/results/readUsed, S write bundles + remaining/
writeUsed, pipeline candidates/prepared, P pending valid/slot/mask/buffer records,
and 66 pointer/count/ownership bits. Verification-only history is excluded.

| Mode / P | Declared parent register bits | Lowered SV register bits | Synthesized fabric FFs |
|---|---:|---:|---:|
| Scalar 16 | 6,322 | 5,682 | 5,300 |
| Dual 16 | 6,322 | 5,042 | 4,722 |
| Scalar 32 | 15,090 | 13,810 | 13,039 |
| Dual 32 | 15,090 | 11,250 | 10,580 |
| Scalar 64 | 40,306 | 37,746 | 36,076 |

These counts come from actual pre-optimization FIRRTL and lowered SystemVerilog,
not inference from total FF savings; see
[rtl-structure.json](../build/activation-memory-lut-scaling-20261106/rtl-structure.json).
Lowered counts exclude random-initialization scaffolding. Synthesis may trim,
share or duplicate further registers; raw declarations are not retained FFs.

The source-located generated statements corroborate constant removal: P16
scalar/dual have 1,024/512 row-mask comparison sites, 1,024/512 returned-selection
sites and 480/224 write-conflict pair sites. Their address row widths differ:
scalar uses 11 row bits at P16; dual uses 12. Halving term count is not a proof
of halving LUT cost.

Repeated comparisons are visible in the actual lowered RTL, not just Scala:
P16 scalar/dual contain 1,024/512 inline pending-slot equality sites but only
64 distinct `(port,slot)` equality expressions. P32 has 4,096/2,048 sites and
128 distinct expressions. Head-relative circular priority has 3P inline tests
but just three distinct nonconstant `slot >= readHead` expressions in both
modes. Thus repeated expressions exist, but counting each occurrence as an
independent synthesized comparator would overstate cost. Synthesis is free to
share or duplicate their cones for timing.

The mapped candidate registers show both pruning and replication:

| Candidate state | P16 scalar FFs | P16 dual FFs | P32 scalar FFs | P32 dual FFs |
|---|---:|---:|---:|---:|
| Selected row-address bits | 704 | 768 | 1,280 | 1,408 |
| Broadcast mask | 1,024 | 512 | 4,096 | 2,048 |
| Candidate valid | 64 | 64 | 128 | 128 |
| Prepared state including replicas | 16 | 8 | 62 | 31 |
| Total candidate state | 1,808 | 1,352 | 5,566 | 3,615 |

These are named FF instances from the preserved synthesized checkpoints
([mapped-state.json](../build/activation-memory-lut-scaling-20261106/mapped-state.json)).
For P16, 64 candidates retain 11 scalar or 12 dual row bits each; unused bank
address bits are gone. The four logical `prepared` bits become 16/8 FFs through
synthesis replication. Narrowing source declarations alone cannot reclaim
bits already trimmed, and source register count need not bound replicated state.
The declared length/enqueued/committed counters are consumed only by profiling
and assertions in this board configuration and are removed in synthesis, as the
worker logs report. Queue occupancy/remaining masks and actual write retirement
remain. Scalar bank `readValid` registers are likewise assertion-only in board
RTL; the synthesized bank subtrees report zero FFs. This distinguishes physical
RAM response timing from verification-only response-history state.

## 5. Measured resources and dominant LUT cones

### Matched synthesis resources

All counts below are **post-synthesis**, not routed utilization. Scalar controls
are verified Phase B reuse; dual measurements are fresh. Raw retained hierarchy,
utilization, timing and project metadata are copied read-only into
[baseline-metadata](../build/activation-memory-lut-scaling-20261106/baseline-metadata/).
Original checkpoints/logs remain under the Phase B evidence directory.

| P / mode / pipeline | Total LUTs | Logic LUTs | LUTRAM | FFs | BRAM tiles | DSPs | Fabric LUTs / share | Fabric FFs / BRAM tiles |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 16 / scalar / 1 | 51,188 | 46,864 | 4,324 | 22,322 | 164.5 | 280 | 29,042 / 56.7% | 5,300 / 16 |
| 16 / dual / 1 | 36,490 | 32,166 | 4,324 | 21,384 | 164.5 | 280 | 14,335 / 39.3% | 4,722 / 16 |
| 32 / scalar / 1 | 140,914 | 134,040 | 6,874 | 39,026 | 212 | 520 | 105,268 / 74.7% | 13,039 / 32 |
| 32 / dual / 1 | 91,515 | 84,639 | 6,876 | 35,908 | 196 | 520 | 55,911 / 61.1% | 10,580 / 16 |
| 32 / scalar / 0 | 196,384 | 189,510 | 6,874 | 33,452 | 212 | 520 | 160,895 / 81.9% | 7,491 / 32 |
| 64 / scalar / 1 | 449,942 | 435,660 | 14,282 | 72,337 | 272.5 | 740 | 387,925 / 86.2% | 36,076 / 64 |

The fresh isolated scalar P16 synthesis exactly reproduces the retained totals,
fabric LUT/FF/BRAM counts and 0/0/363 synthesis diagnostics. Thus the P16 resource
delta is also reproduced with a fresh current-host scalar control, rather than
depending solely on the retained report.

The fabric has **zero LUTRAM and zero DSPs** in all six reports. Scalar storage
maps to RAMB18 primitives (32/64/128 instances at P16/32/64); global activation
data capacity is constant. Dual P16 maps to 16 RAMB36E1s; dual P32 maps to 32
RAMB18E1s, both 16 tiles. The increasing LUT use is combinational control and
data selection, including logic rebuilt under RAM-bank hierarchy, rather than
activation bits becoming distributed RAM. BRAM granularity/fragmentation also
increases with P. A smaller count of source arrays cannot by itself predict the
dual-port primitive allocation.

Fabric LUT growth is 3.625× from P16→32 and 3.685× from P32→64, broadly consistent
with quadratic replicated structures. At P32, enabling pipelining reduces fabric
LUTs by 55,627 while adding 5,548 fabric FFs; the total design falls by 55,470
LUTs. That is measured evidence that reshaping preparation/selection matters.
It is a scalar on/off comparison, not a measured dual-port pipelining benefit.
The dual fabric still grows 3.90× from P16 to P32; the area reduction changes
the constant factor rather than removing quadratic scaling.

### Checkpoint cone attribution

The read-only [checkpoint inspection](../build/activation-memory-lut-scaling-20261106/inspect_checkpoint.tcl)
starts from register D/enable/reset pins or physical RAM command input pins,
traverses combinational fan-in with sequential boundaries, and counts LUT
primitive instances inside the fabric. Sink names classify candidate preparation,
results/arrived, reservation state, pending metadata, writes/remaining and ownership.
Membership lists preserve overlap and the unclassified remainder for review.

| Sink group | P16 scalar LUT cells | P16 dual LUT cells | P32 scalar LUT cells | P32 dual LUT cells |
|---|---:|---:|---:|---:|
| Read preparation: address/mask/valid/prepared | 16,195 | 7,298 | 62,544 | 31,394 |
| Response assembly: results/arrived | 6,439 | 3,344 | 24,673 | 12,820 |
| Physical RAM command inputs | 5,176 | 3,023 | 16,059 | 9,781 |
| Write queue/remaining/head/count | 2,626 | 1,100 | 9,247 | 4,722 |
| Ownership/other state | 1,400 | 449 | 4,640 | 2,205 |
| Read reservation/request/needed state | 949 | 550 | 3,371 | 1,800 |
| Pending RAM metadata | 660 | 388 | 2,482 | 1,333 |

These groups **overlap** and do not sum to Slice LUT utilization. The checkpoint
contains 30,808 LUT cell instances in the fabric, while the utilization report
counts 29,042 Slice LUTs; primitive-instance counts and utilization accounting are
different metrics. Of those cells, 15,992 reach only the read-preparation sink
group and 6,380 only response assembly. Thus read preparation is the largest
observed cone, with response reconstruction second. This does not isolate every
LUT into source-level comparators versus priority gates; shared logic, hierarchy
rebuilding and LUT combining prevent that attribution from declaration counts.
Finer P16 scalar attribution gives 15,986 LUT cells in broadcast-mask FF fan-in,
10,734 in candidate-address FF fan-in and 2,076 in candidate-valid FF fan-in.
The mask cone includes the priority/address-selection logic feeding its equality
tests and substantially overlaps the address cone. It is not 15,986 isolated
equality-gate LUTs. This identifies candidate address/mask preparation as a more
specific target than the relatively small scalar bank-decode expression alone.
P32 scalar contains 113,988 LUT cells, with 62,041 exclusive to preparation and
24,569 exclusive to response assembly. Thus the same two costs grow strongly
at P32, rather than the P16 attribution merely being assumed at higher P.
P16 dual contains 15,158 LUT cells. The preparation cone falls 54.9%, response
assembly 48.1%, and physical RAM commands 41.6%; these overlap-aware cell changes
explain the direction of the measured fabric Slice LUT reduction.

Raw results: [cone counts](../build/activation-memory-lut-scaling-20261106/baseline-cones-p16/cone-counts.tsv),
[LUT membership](../build/activation-memory-lut-scaling-20261106/baseline-cones-p16/cone-membership.tsv),
and [register identities](../build/activation-memory-lut-scaling-20261106/baseline-cones-p16/fabric-registers.tsv).

### Runtime and warnings of retained controls

| Scalar control | Synthesis command elapsed (s) | Logged tool peak (MB) | Overall peak PSS (MB) | Errors / critical warnings / synthesis warnings |
|---|---:|---:|---:|---|
| P16/on | 542.5 | 4,230.098 | 5,919.370 | 0 / 0 / 363 |
| P32/on | 991.1 | 4,951.520 | 6,828.917 | 0 / 0 / 997 |
| P32/off | 2,127.2 | 7,286.098 | 9,601.193 | 0 / 0 / 997 |
| P64/on | 10,814.6 | 17,131.719 | 25,959.476 | 0 / 0 / 502 |

Tool peak, PSS and command elapsed have different scopes. These are retained
Phase B measurements, not fresh runtime comparisons. Existing RAM collision/
output-pipeline advisories remain. P64's intermediate DSP request exceeded 740,
with 100 rejected allocations and final utilization of 740; final mapped DSP
count is not the intermediate request of 840.

Fresh dual synthesis records are P16: `synth_design` elapsed **456 s**, peak
4,205.410 MB and overall peak PSS 5,925.148 MB, with **0/0/386** errors/critical
warnings/warnings; P32: elapsed **847 s**, peak 4,637.066 MB and overall peak PSS
6,545.881 MB, with **0/0/932**. P32's complete root synthesis command takes
1,000.1 s, including project preparation/reporting. P16's combined standard
build spans 19 min 39 s in its Vivado log; its implementation run wait is
9 min 47 s. These are observed runtimes, not statistically controlled host
performance improvements. Read-only analysis overlapped some stages; the long
P32 route also overlaps the fresh P16 control, with at most one synthesis worker.
The worker logs explicitly recognize `RamTdpWf` as a true dual-port RAM template.

## 6. Controlled P16/P32 dual-port comparison

This summary uses synthesis resources and routed WNS only where separately
measured. Dashes mean unavailable. Scalar cycles/resources are verified Phase B
reuse; current dual cycles are fresh exact-reference measurements.

| P | DUALPORT | PIPELINING | Cycles | Fabric LUTs | Total LUTs | FFs | BRAM | DSP | Routed WNS |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| 16 | false | 1 | 305,714 | 29,042 | 51,188 | 22,322 | 164.5 | 280 | −0.014 ns |
| 16 | true | 1 | 294,677 | 14,335 | 36,490 | 21,384 | 164.5 | 280 | +0.333 ns |
| 32 | false | 1 | 153,538 | 105,268 | 140,914 | 39,026 | 212 | 520 | — |
| 32 | true | 1 | 153,468 | 55,911 | 91,515 | 35,908 | 196 | 520 | −1.130 ns |

Cycle changes dual−scalar are **−11,037 (−3.610%) at P16** and **−70 (−0.0456%)
at P32**. P16 total LUTs change by −14,698 (−28.7%), logic LUTs by −14,698
(−31.4%), FFs by −938 (−4.20%), fabric LUTs by −14,707 (−50.6%) and fabric
FFs by −578 (−10.9%). LUTRAM remains 4,324; BRAM remains 164.5 tiles and DSPs
280. The fabric changes from 32 RAMB18E1s to 16 RAMB36E1s, both 16 tiles.
Whole-design mapping also changes slightly outside the fabric (+9 LUTs), so
the total delta is not attributed solely to deleting bank instances. P32 changes
are tabulated below; no half-area estimate is substituted.

| Resource, dual−scalar | P16 absolute / percent | P32 absolute / percent |
|---|---:|---:|
| Total LUTs | −14,698 / −28.71% | −49,399 / −35.06% |
| Logic LUTs | −14,698 / −31.36% | −49,401 / −36.86% |
| LUTRAM | 0 / 0% | +2 / +0.029% |
| FFs | −938 / −4.20% | −3,118 / −7.99% |
| BRAM tiles | 0 / 0% | −16 / −7.55% |
| DSPs | 0 / 0% | 0 / 0% |
| Fabric LUTs | −14,707 / −50.64% | −49,357 / −46.89% |
| Fabric FFs | −578 / −10.91% | −2,459 / −18.86% |
| Fabric BRAM tiles | 0 / 0% | −16 / −50% |

P32 dual uses 68.0% of nominal LUT capacity, 13.3% FFs, 53.7% BRAM and 70.3%
DSPs. It leaves 43,085 nominal LUTs versus scalar's 6,314-LUT overrun. Mapping
outside the fabric changes by −42 LUTs; parameter initialization sets remain
identical (212 files at P16, 308 at P32).

Each dual configuration has its own `rtl/`, `vivado/`, logs, command JSON and
simulation artifacts in the evidence root. Source snapshots are content-identical;
test and generation settings separately disable verification/profiling in board
RTL. No model parameter or saved expected output is regenerated.

## 7. Functional checks and inference performance

The existing eight dual-port `BankedActivationMemorySpec` cases pass with
`PIPELINING=1` (P2/P8, four cases each). They cover mapping/capacity, duplicate
broadcasts, random sparse masks/padding, per-port conflicts, ordered response
identity, full reservations under response stalls, write commits and buffer
ownership, channel-spaced addresses, reset/restart cancellation and C<P. P2 dual
correctly selects no preparation stage; P8 exercises registered preparation.
Higher-P exact inference adds full production P16/P32 geometry, not exhaustive
high-P reset/conflict coverage.

Production Scala compilation passed in an isolated source snapshot. Exact
`top.ModelTopTest` passes the saved vector for P16/dual/on, P32/dual/on and
P16/dual/off, including strict provenance, output values, masks and final packet.
The preserved scalar controls use the same source and cohort. Detailed stage,
lane, parameter and delivery lines are retained in each run log.

The two existing pipeline-planner tests and ten dispatcher tests also pass with
pipelining enabled under Verilator, covering independent stalled lanes,
reservation isolation, accepted metadata, reset cancellation and broadcast
delivery. In total the fresh focused protocol/planning checks are **20 tests
across three suites**, plus the three saved-model tests. The earlier optional
Treadle dispatcher run was deliberately stopped for host runtime after a thread
dump showed active simulator evaluation; it is not a functional failure or an
additional completed suite. Its log, thread dump and simulator files remain.

| Stage | P16 scalar/on cycles | P16 dual/on cycles | P32 scalar/on cycles | P32 dual/on cycles |
|---|---:|---:|---:|---:|
| Conv1 | 25,130 | 14,205 | 12,584 | 12,584 |
| Pool1 | 2,308 | 2,196 | 1,188 | 1,188 |
| Conv2 | 226,182 | 226,182 | 113,286 | 113,286 |
| Pool2 + tail | 1,190 | 1,190 | 672 | 602 |
| Linear1 | 50,205 | 50,205 | 25,109 | 25,109 |
| Linear2 | 271 | 271 | 271 | 271 |
| Softmax | 421 | 421 | 421 | 421 |
| Execution including seven transitions | 305,714 | 294,677 | 153,538 | 153,468 |

| Traffic / stalls | P16 scalar/on | P16 dual/on | P32 scalar/on | P32 dual/on |
|---|---:|---:|---:|---:|
| Conv1 write-stall cycles | 23,394 | 0 | 11,613 | 11,613 |
| Pool1 read-stall cycles | 726 | 614 | 390 | 390 |
| Pool2 read-stall cycles | 390 | 390 | 263 | 194 |
| Linear1 physical activation reads | 25,088 | 50,176 | 12,544 | 25,088 |
| Linear2 physical activation reads | 128 | 256 | 128 | 128 |
| Total physical activation reads | 69,934 | 95,150 | 57,390 | 69,934 |

Conv1's improved P16 schedule is consistent with two lane halves committing
destinations in different channels through separate ports. The measured stall decrease
and stage-cycle decrease are different counters; they must not be equated.
P32 preserves Conv1 stalls and improves Pool2. Dual mode is consequently neither
a universal bandwidth increase nor a universal latency penalty.

The model's Conv1 channel stride is 784. For aligned per-position output packets,
`channel*784+position` selects one scalar bank at P16 because 784 mod 16=0,
but two independent half-ports in dual mode. At P32, scalar banking already
selects two banks because 784 mod 32=16; dual's 16-bank layout selects one array
with two ports. Both therefore have two service destinations for that aligned
pattern, consistent with the unchanged P32 Conv1 cycles. Linear2's ten active
lanes cross P16's half boundary of eight but stay within P32's half of sixteen,
explaining why its physical-read doubling occurs only at P16.

The same address in opposite halves requires two physical reads in dual mode.
Conversely, two different rows of the same physical bank can issue together if
their lanes belong to opposite halves. Two lanes in one half accessing addresses
that differ only in the removed scalar bank bit serialize in dual mode, even
when scalar mode would use different banks. Unused capacity on the other port
cannot help. Maximum P values/clock requires every half's requests to distribute
across its B banks; no test establishes all-pattern peak bandwidth at P16/P32.

As a secondary latency comparison, P16 dual pipelining off/on takes
294,210/294,677 cycles: **+467 (+0.1587%)**. The matched scalar off/on control is
305,161/305,714: +553 (+0.1812%). Dual/off stages are
14,177 / 1,972 / 226,166 / 994 / 50,204 / 270 / 420. This measures the pipeline's
workload latency cost, not its area or timing benefit in dual mode.

### Host issues and preserved failures

The shell's native Vivado setup lives in
`/mnt/games/Xilinx/2026.1/Vivado/settings64.sh`, sourced by interactive `.bashrc`.
Initial noninteractive PATH-only attempts, including the root Make command,
failed before starting Vivado; their logs remain. Subsequent standard flows
explicitly source the existing installation. Docker socket access is unnecessary.

The cached sbt 1.12.15 launcher is used with workspace-local copies of existing
boot/dependency caches; no dependency installation was needed. Java is 17.0.21,
Verilator 5.052 and native compiler jobs are four. ChiselTest 0.6.2's generated
harness uses `WData`, absent from this Verilator's headers. The initial run fails
C++ compilation before simulation and is retained under
`failed-native-5.052-simulations/`. A host-only Make definition,
`CXXFLAGS+=-DWData=uint32_t`, restores the 32-bit word type. PCH host settings
match the earlier Phase B workaround. No RTL, library source, test assertion or
expected output is patched. An initial P16 board-generation invocation also
failed because the isolated snapshot omitted its `scripts` link; generation was
retried after adding the link, reusing the passed simulation. Both attempts remain.

During the long P32 route, the fresh scalar P16 control was moved into its own
parallel driver with the same thread limits and separate project. After recording
P32's actual build exit 2, the original serial queue refused that already-existing
P16 destination (`FileExistsError`), preventing a duplicate control run. Its
coordination error is preserved separately from Vivado outcomes; P16's independent
records show synthesis exit 0 and the expected setup-failed build exit 2.

## 8. Routed timing and physical fit

P16 dual-port completes standard routing with WNS/TNS **+0.333/0 ns**, WHS/THS
**+0.039/0 ns**, and WPWS/TPWS **+3.870/0 ns**. Its worst setup path has nine
LUT levels, 9.005 ns data delay (1.698 ns logic / 7.307 ns routing), from
`fabric/readHead_reg[1]` to Conv2
`stage_2/stage/windows/cache/ram_2_reg_0_31_0_5/RAMA/WE`.
There are zero no-clock and unconstrained internal endpoints. External RESET/
UART delay exceptions remain the production exceptions, not newly waived paths.

The critical cone follows `arrived(readHead).andR` and `readUsed(readHead)` into
`fabric.io.response.valid`, stage response gating, metadata dequeue and
`BufferedConvControl.cache.io.write := io.response.fire`, then cache write
selection. The routed path passes a response-valid net with fanout 76 and the
final cache write-enable with fanout 168. Routing is 81.1% of data delay.
Thus this run's worst path is response completion/refill gating, rather than
the historical write-head-to-global-BRAM path. A narrow per-slot completion
reduction before head selection is a concrete follow-up to evaluate without
adding a pipeline stage; source factoring alone does not guarantee a new netlist.

The matched scalar P16 standard route has WNS/TNS **−0.014/−0.037 ns**, with
four failing setup endpoints; WHS/THS **+0.047/0 ns** and WPWS/TPWS
**+3.870/0 ns** pass. Its worst path runs from `fabric/writeHead_reg[1]` to
`fabric/memoryA_bank_7/ram_reg/ADDRARDADDR[7]`, nine LUT levels, 9.364 ns data
delay (1.767 ns logic / 7.597 ns routing). Standard timing acceptance rejects
the build and preserves `ShengtengMiniTop_routed_error.dcp`; no recovery or
timing tolerance is applied. Dual mode improves matched WNS by **0.347 ns**
and moves the worst endpoint to response/refill gating. These are different
paths, not a same-endpoint delay measurement.

| Routed metric | P16 scalar | P16 dual | P32 dual |
|---|---:|---:|---:|
| Setup WNS / TNS (ns) | −0.014 / −0.037 | +0.333 / 0 | −1.130 / −1,389.039 |
| Hold WHS / THS (ns) | +0.047 / 0 | +0.039 / 0 | +0.041 / 0 |
| Pulse WPWS / TPWS (ns) | +3.870 / 0 | +3.870 / 0 | +3.870 / 0 |
| Worst setup logic levels | 9 LUTs | 9 LUTs | 11 LUTs |
| Data delay: logic / routing (ns) | 1.767 / 7.597 | 1.698 / 7.307 | 1.534 / 8.930 |
| Fully routed / routable nets | 84,449 / 84,449 | 69,573 / 69,573 | 146,952 / 146,952 |
| Routing errors | 0 | 0 | 0 |
| Reported congestion windows | None | None | 2 initial-router windows, level 5 |
| Routed LUTs / FFs | 47,802 / 22,562 | 32,783 / 21,624 | 87,253 / 36,403 |
| Routed BRAM tiles / DSPs | 164.5 / 280 | 164.5 / 280 | 196 / 520 |

The scalar P16 failure is a setup failure in a fully routed design, not a
capacity, routing-connectivity or numerical failure. Its separate read-only
route analysis uses the standard error checkpoint; no rerouting is performed.

P32 dual's worst setup path is `fabric/writeHead_reg[0]` →
`fabric/memoryA_dual_1/ram/ram_reg/ADDRBWRADDR[6]`. The 10.464 ns data path has
11 LUT levels and 8.930 ns routing delay (85.3%). The launch head bit has
**fanout 607**; a decoded selection net has fanout 168. The path crosses head
selection of remaining/address fields, bank/lane priority, `writeAddress_2[3]`
selection and the dual-port read/write address mux before the RAM address pin.
The top ten reported setup paths all originate at write-head state and terminate
at global RAM addresses or write data. Thus the dominant measured P32 timing
family is write delivery, not the largest read-preparation area cone. Port A/B
in the architectural mapping refers to wrapper ports: synthesis can permute the
physical primitive ports; this path's last wrapper net is `io_addr_a[3]` although
the endpoint is a primitive B-address pin.

P32 has **4,695 failing setup endpoints out of 140,934**. Hold/pulse width pass,
with zero no-clock or unconstrained internal endpoints, but this is not 100 MHz
closure. The normal timing gate rejects the build and preserves its routed error
checkpoint. No synthesis slack is presented as routed timing. P32 scalar synthesis
exceeds capacity and
does not qualify for placement/routing. Only configurations within all four
resource limits proceed through standard implementation; timing failure is
preserved without additional post-route optimization.

Historical corrected-pipeline P16 scalar routing reported WNS/TNS
**+0.085/0 ns**, WHS/THS +0.045/0 ns, nine LUT levels, 9.270 ns data delay
(1.659 logic / 7.611 routing), and 84,357/84,357 fully routed nets. The path was
`fabric/writeHead_reg[0]` → `fabric/memoryA_bank_2/ram_reg/ADDRARDADDR[7]`.
Those measurements precede Phase B and use an older cohort/source identity.
They motivate inspecting write-head selection but do **not** establish current
P16 closure or a matched dual-port timing comparison.

In the verified current scalar P16 synthesis report, the reported worst path
instead runs from Conv2 `windows/loadChannel_reg[0]` to
`fabric/needed_0_12_reg/D`, with 12 levels and 8.473 ns estimated data delay.
The report explicitly marks nets unplaced. This path is useful preparation for
route analysis, not evidence of 100 MHz physical closure or the routed bottleneck.

Read-only route-status and congestion reports supplement the standard timing,
clock/coverage, exceptions, DRC and methodology reports. Simulation and successful
synthesis alone establish none of these. No device is programmed in this task.

P16 dual has **69,573/69,573** routable nets fully routed, zero routing errors,
and no placer or initial-estimated-router congestion windows above level 5.
Its routed utilization is 32,783 LUTs, 21,624 FFs, 164.5 BRAM tiles and 280 DSPs;
these routed counts are separate from the synthesis comparison table. The
standard acceptance receipt records timing/implementation PASS and binds the
bitstream SHA256
`222d421770ab2208148580c561835cbd3ffb9f2dc1fcec5dba72d5dd10d22f73`.
Existing findings remain, including the external UART CDC diagnostic,
`LUTAR-1` reset advisory, `SYNTH-6` RAM-output-pipeline advisories and `CFGBVS-1`
configuration-voltage warning. This is scoped routed timing evidence, not a
general CDC/electrical board signoff.

P32's placer report finds no congestion windows above level 5; initial-router
analysis reports two **level-5 eastward windows**: Global and Long, with reported
`Percentage Tiles` values 7.340% and 26.358%. The fabric contributes 76% and 74%
of their cells. These are the report's window statistics, not whole-chip congestion
percentages. Full connectivity is achieved, so the failure is setup timing,
not an unrouted-net or nominal resource-capacity failure.

Fresh scalar P16 takes 587.6 s for the complete synthesis command and 860.1 s
for its synthesis-reusing, timing-rejected standard build. Its synthesis kernel
is 475 s, peak 4,229.867 MB and overall peak PSS 5,757.378 MB. P32's standard
build takes 4,366.0 s; `route_design` alone is **58 min 43 s**, logged peak
4,325.703 MB. Its worker was observed actively using both configured CPUs with
zero process swap. Runtime is therefore a significant practical cost of this
configuration even though its nominal LUT fit improves. No additional post-route
recovery is run for either timing failure.

## 9. P64 limits

At P64 the existing scalar fabric alone needs 387,925 LUTs, 2.88× the device's
134,600 LUT capacity; the whole design needs 449,942. Holding the measured
62,017 nonfabric LUTs fixed leaves 72,583 for the fabric: an **81.3% fabric
reduction** would be required merely to reach nominal capacity. This is budget
arithmetic, not a prediction of an optimized netlist or routable headroom.
The design also consumes all 740 DSPs and already remaps rejected DSP demand.

Fixed-half mapping also creates a P64 performance risk independent of area:
Phase B's Conv1 retains only original lane IDs 0–31, all in the lower dual half.
For aligned Conv1 output packets, scalar P64's stride 784 reaches four banks
(offsets 0/16/32/48), while dual B32 reaches two banks using only their A ports.
Packet skew and scheduling determine the actual stage cost; no P64 dual cycle
measurement is claimed. The P16 speedup cannot be extrapolated to this geometry.

Dual mode retains 256 port/slot candidates and 8,192 eligible candidate-mask
bits plus 2,048 eligible pending-mask bits. It preserves quadratic complexity
while reducing constants. Row address width increases one bit. A factor-of-two
reduction in selected source terms cannot be assumed to solve an 81.3% measured
fabric budget deficit. No P64 synthesis campaign is launched here.

At P32 scalar, the nominal excess is only 6,314 LUTs (4.69% of the device),
requiring approximately 6.0% fabric savings if everything else were fixed.
Thus a measured P32 dual synthesis is a meaningful implementation gate, while
P64 needs a more substantial structural change plus a separate DSP strategy.

## 10. Ranked next architectural experiments

These are proposed follow-ups only. None is implemented by this investigation.
They must preserve four-slot ownership, physical commit semantics, cancellation,
stable stalled responses and exact broadcast masks.
Use `DUALPORT=true, PIPELINING=1` as the measured area baseline for these studies.
For P32 at 100 MHz, prioritize the measured write path; for P64 area, prioritize
candidate address/mask preparation. These are distinct optimization objectives.

| Rank / candidate | Observed cost addressed | Expected resource and timing trade-off | Throughput / correctness risks | Complexity / applicability |
|---|---|---|---|---|
| 1. Localize write-head selection and physical-port address delivery | Actual P32 worst-ten path family; write-head fanout 607, 11 levels and 85.3% routing on the worst path | Evaluate port-local head/payload muxing and bank decode before head selection; examine whether the dual read/write address mux can use registered buffer role instead of late grant-dependent selection on enabled accesses. Some decode duplication or extra FFs may improve locality; BRAM/DSP unchanged. No numerical LUT/timing saving is predicted | Preserve head-only FIFO policy, lowest eligible lane, exact written mask, immediate retire/refill and physical commit fence. Any disabled-port address simplification must prove equivalence whenever enabled, including load, reset and ownership transitions. No serialization or extra stage initially | Moderate; head/decode work applies to both, shared read/write address mux specifically dual |
| 2. Simplify candidate address/mask preparation, with shared decode and local requester sets | Largest measured LUT cone; mask preparation contains most of its address-priority/equality network | Potentially fewer mux inputs and repeated eligibility/duplicate predicates; no required BRAM increase or new FF stage. Synthesis can already share identical expressions, and shared high-fanout decodes may need local duplication; source factoring alone is insufficient evidence | Keep each port's refill-on-consume behavior, same oldest slot and lowest lane. Shared equality must include bank/half identity, avoid cubic reductions and retain worst-case distinct addresses | Moderate; both modes, using P versus P/2 eligible sets explicitly; strongest area target for P64 |
| 3. Factor completion before head selection; localize returned data and pending-slot decode | Second-largest area cone, SP² response terms, and the measured P16 dual read-head-to-refill timing path | Compute each slot's completion locally before selecting one Bool, and evaluate shared head/decode selection for payloads. Potentially less head fanout/depth and narrower control routing without a new register stage; little expected BRAM change | Preserve same-edge completion visibility, padding-only slots, simultaneous recycle/retire, stable stalled payload, all returns and FIFO identity. No extra serialization or fewer reservations | Moderate; both modes, stronger static exclusions in dual; this does not directly cut P32's worst write-head path |
| 4. Factor write-conflict readiness checks | S pairwise conflict networks and head retirement/queue availability; separate from the observed payload-selection path | Shared bank decode/occupancy or bounded hierarchical detection may reduce repeated equality terms and readiness depth. Additional occupancy state could cost FFs; BRAM unchanged | Must preserve immediate retire/refill and commit count. Naive bank-occupied summaries are insufficient for two ports with fixed half ownership, sparse masks and partially committed packets | Moderate; both, with separate bank-versus-port conflict domains |
| 5. Narrow candidate/pending metadata to physical ownership | SP²/P² mask declarations and routing | Half masks are already eliminated in observed dual RTL; merely writing narrower vectors will not recover those bits again. Further savings need a different encoding; compact IDs trade FFs for decoder LUTs | A single lane ID cannot encode arbitrary duplicate subsets without recomputation. Recomputed masks must remain tied to the accepted request after recycle/reset | Moderate to high; both, particularly dual-local masks |
| 6. Static per-stage transport-position assignment for dual writes | Original compute IDs can occupy only one dual half, as in P64 Conv1 | An elaboration-time wiring permutation could distribute active result owners over both halves while retaining destination addresses, avoiding an unrestricted runtime crossbar. No inherent BRAM or FF increase; area benefit is not established | Keep original compute/parameter identity separate from physical packet position. Recheck enables, accepted queue pops, stable packets, last/count/commit fences and arbitration cycles. No P64 throughput improvement is measured here | Moderate; primarily dual, without changing arithmetic work assignment or adding a public flag |
| 7. Hierarchical/local arbitration or unrestricted dual request-to-port mapping | Large global selectors and fixed-half bandwidth restrictions | Could reduce long wires and improve access balance; flexible port steering adds arbitration, conflict and response metadata and can erase current constant trimming. No guaranteed BRAM saving | Preserve oldest eligible slot, broadcast ownership, exactly-once issue and same-edge throughput. Fixed groups can strand bandwidth; dynamic reassignment can double-issue duplicates or create write collisions | High; defer until targeted decode/response experiments are measured |

No additional read stage is justified by P32's measured worst write path.
Try the structural write-selection simplifications first. If they fail, the
observed head-to-BRAM path provides evidence for evaluating a **write-side**
candidate boundary separately: it would add FFs and potentially replicated
selectors, could add first-write/drain latency, and must retain steady-state
issue rate, queue credits and the physical commit barrier. No such stage is
implemented, and its cycle/area benefit cannot be assumed. Existing read
preparation already reduces scalar P32 area but adds measured pooling latency.

## 11. Evidence and completion status

The required investigation is complete: sources/artifacts/constraints are matched;
the dominant area cones and structural growth are identified; dual mode reduces
measured P16/P32 resources; 20 focused tests and three exact saved-model runs pass;
P16 dual closes routed 100 MHz timing; P32 fits and fully routes but fails setup;
and the next timing and area targets are ranked separately. P32 scalar routing
is skipped under the capacity gate. Optional P16 pipeline-off verification measures
cycles only; its dual synthesis/timing benefit is unavailable. P64 uses structural
and retained scalar evidence, with no fresh campaign. Numerical evidence is one
frozen cohort plus synthetic protocol tests, not exhaustive/formal equivalence
or physical-board inference.

The evidence root contains source snapshot/cache setup, failed host attempts,
exact command JSON, frozen-reference audit, generated RTL and parameter partitions,
simulator products, FIRRTL/Verilog counts, checkpoint cone membership, and isolated
Vivado projects/logs/reports/checkpoints. Original Phase B evidence is preserved.
No public flag, production hardware, model/reference, constraint, commit or push
is introduced.

The final [integrity check](../build/activation-memory-lut-scaling-20261106/integrity-check.json)
reports all required new builds finished, matching RTL identities, strict saved
reference provenance, **226 protected files unchanged**, unchanged source
snapshots and unchanged retained report hashes. The only working-tree addition
is this document. Canonical collected results are
[benchmark-results.json](../build/activation-memory-lut-scaling-20261106/benchmark-results.json),
[functional-results.json](../build/activation-memory-lut-scaling-20261106/functional-results.json),
and [test-results.json](../build/activation-memory-lut-scaling-20261106/test-results.json).
Both timing-failed standard builds return exit 2 and emit `Timing 38-282`; their
failures are retained. P16 dual alone has a timing-accepted bitstream, which was
not programmed. No setup/hold limit, assertion or reference was relaxed.
