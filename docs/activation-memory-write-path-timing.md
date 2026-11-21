# Activation-memory write-path timing experiments

P32 timing closure is still pending. The completed logic trials below preserve
functional results and cycles, but none meets the timing targets. Their source
snapshots and failed routing evidence are retained. The current trials prepare
per-slot lane winners and co-capture immutable bank-equality metadata at the
existing write-packet acceptance boundary. Port-mask and payload-mux ordering
are varied in the controlled comparisons below.

The target is `mnist_int8`, `DUALPORT=true`, `PIPELINING=1`, on
`ShengtengMiniTop`, `xc7a200tfbv484-2`, with the existing 50 MHz input and 100 MHz
PLL domain. Memory layout, FIFO write order, lowest-lane priority, commit fences,
transaction throughput, integer arithmetic and quantization remain fixed. The
saved integer reference and model artifacts are reused unchanged.
Validation uses batch 1 and one saved vector, with requantization precision 32
and Softmax precision 24. The manifest is
`verification/vectors/mnist_int8/reference.json`, SHA-256
`7897173514b53bc8fe9b2d023fd8171d83ea332c8d384298a0eaef4acc60985c`.

Acceptance requires P32 routed WNS with reasonable positive margin (working
target at least +0.200 ns), zero TNS, passing hold/pulse-width and normal route
checks. Preserve the existing P16 +0.333 ns result. Inference/transaction cycle
targets are **153,468 / 153,503** at P32 and **294,677 / 294,736** at P16.
Simulation and routed timing do not establish physical board execution.

## Completed standard routed trials

These runs use Vivado 2026.1 build 6511674, the full production constraints and
default implementation flow, including its existing physical optimization.
There is no extra post-route recovery. Each change starts from the original
production source unless stated otherwise. Thread settings are synthesis 1,
implementation 2 for this table.

| Trial | Structural change | P32 WNS (ns) | P32 TNS (ns) | P16 WNS (ns) | Decision |
|---|---|---:|---:|---:|---|
| C0 | Original production | −1.130 | −1,389.039 | +0.333 | Baseline |
| C1 | Decode each slot's bank matches before head-mask selection | −1.751 | −5,461.199 | +0.315 | Reject |
| C2 | Resolve each slot/port's lane priority before one-hot head selection | −0.854 | −910.419 | +0.107 | Reject |
| C3 | Select BRAM read/write address using active buffer role instead of late write grant | −4.836 | −31,854.787 | +0.198 | Reject |

C1 and C2 retain the original global head payload mux. C2 reduces the targeted
head-to-BRAM path from 11 to eight LUT levels, but its routing still dominates:
10.352 ns data delay comprises 1.219 ns logic and 9.133 ns routing. It also
regresses P16. C3 reduces the targeted path to six LUT levels yet worsens its
delay to 14.006 ns, comprising 1.009 ns logic and 12.997 ns routing. Its P32
route completes all 146,801 routable nets with zero routing errors; this is a
completed timing failure, not an incomplete-route estimate.

| Trial | P32 synthesis LUTs | P32 FFs | P16 synthesis LUTs | P16 FFs |
|---|---:|---:|---:|---:|
| C0 | 91,515 | 35,908 | 36,490 | 21,384 |
| C1 | 93,269 | 35,937 | 36,752 | 21,392 |
| C2 | 93,811 | 35,907 | 37,876 | 21,392 |
| C3 | 91,027 | 35,935 | 35,816 | 21,386 |

BRAM/DSP mapping stays at 196/520 for P32 and 164.5/280 for P16.
Lower logic depth or lower LUT count alone did not predict routed improvement.

The role-based mux requires `active && isDestination`: after initial loading,
an inactive fabric can legally read buffer A while the retained loading flag
also identifies it as the destination. Plain `isDestination` would therefore
select the wrong address. The validated C3 expression preserves enabled
accesses, but its measured physical result rules it out.

## Additional measured trials and concurrency

C5 uses the original C0 logic with a source `max_fanout = 32` attribute on
`writeHead`, restricted to pipelined dual-port fabrics with P≥32 and more than
one queue slot. The baseline critical register has fanout 607. The attribute
permits local synthesis replication without adding a logical pipeline stage.
It was rejected after completed routed timing. See AMD's
[MAX_FANOUT documentation](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/MAX_FANOUT).

The user authorized higher concurrency on the 16-core, 32 GB Linux host. New
baseline and candidate builds use synthesis 4 and implementation 8, with
`FPGA_THREADS=8`. An unchanged C0 P32 control runs in a separate Git worktree
with these settings. Compare C5 both with that matched control and with the
historical −1.130 ns baseline. Do not attribute a thread-setting effect to the
source change. Synthesis phases are staggered, with a RAM availability gate
before the next four-worker synthesis starts.
The control's reported synthesis time fell from 14:07 to 10:47 and routing from
58:43 to 47:55, while final timing stayed identical. These are observed stage
times with other jobs running, rather than an isolated runtime benchmark.

C5 passes 44 focused checks (including 16 additional pipelined dual-port cases)
and both saved-model comparisons at the
exact target cycles. Its 88 protocol fingerprints and 133/245 P16/P32 profiling
records match the baseline. Emitted P16 hardware matches the baseline after
normalizing comments and diagnostic source-line numbers; P32 additionally has
exactly one fanout attribute. Assertion conditions and messages are retained.
The three BlackBox resources remain unchanged.

The higher-thread C0 control synthesizes to the original 91,515 LUTs, 35,908 FFs,
196 BRAM tiles and 520 DSPs. Its mapped head bit still drives 607 loads. Its
completed route exactly reproduces the original −1.130 ns WNS, −1,389.039 ns
TNS, +0.041 ns hold slack and +3.870 ns pulse-width slack. All 146,952 routable
nets are fully routed, with zero routing errors. The matched C5 synthesis confirms physical head
replication and a lower maximum direct fanout:

| Synthesis 4 / implementation 8 configuration | Synthesis LUTs | Synthesis FFs | Physical head registers | Maximum head loads | Routed WNS (ns) |
|---|---:|---:|---:|---:|---:|
| C0 control | 91,515 | 35,908 | 6 | 607 | −1.130 |
| C5 fanout limit | 90,801 | 35,950 | 36 | 31 | −2.507 |
| C7 per-slot winners, no fanout attribute | 89,183 | 35,926 | — | — | −1.536 |
| C8 cached bank equality on C7 | 89,157 | 36,870 | 2 | 7 | −0.891 |
| C9 complete per-slot port accesses on C8 | 107,308 | 36,882 | 8 | 128 | Pending |
| C10 port masks before head, shared payload after head | 93,251 | 36,891 | 2 | 120 | Not run |

C0/C5/C7 retain 6,876 synthesis LUTs used as memory; C8/C9/C10 have 6,874. All retain
196 BRAM tiles and 520 DSPs.
C5's final TNS is −8,426.724 ns, hold slack +0.047 ns and pulse-width slack
+3.870 ns; all 146,469 routable nets complete with zero errors. Its head-to-BRAM
path is −2.475 ns, four LUT levels and 11.943 ns delay (0.799 ns logic,
11.144 ns routing). The global worst path is a stage-0 weight BRAM to DSP input.
The fanout attribute is removed from subsequent trials.

C7 reduces the head-to-BRAM path to five LUT levels and −0.819 ns slack, but
moves the global worst path to a queued address bit through winner-conflict
logic into a BRAM address. That path has 12 LUT levels and 10.867 ns delay
(1.639 ns logic, 9.228 ns routing). Final TNS is −4,926.015 ns, hold slack
+0.047 ns and pulse-width slack +3.870 ns; all 144,502 routable nets complete
with zero errors. This is not closure. Routed C7 utilization is 84,976 LUTs,
36,533 FFs, 196 BRAM tiles and 520 DSPs.
P16 retains the original hardware. A fresh C8 P16 standard regression with the
original synthesis 1 / implementation 2 settings reproduces +0.333 ns WNS,
zero TNS, +0.039 ns hold slack and +3.870 ns pulse-width slack. The complete
build passes; all 69,573 routable nets complete with zero errors. DRC,
methodology, CDC and timing-coverage summaries match the original exactly,
including zero unconstrained internal endpoints and the existing UART/reset,
RAM-pipeline and configuration-voltage findings. This establishes the timing
regression target under the existing constraints, without claiming general
CDC/electrical board signoff or board execution.

## Verification and evidence

C1–C3 pass 28 focused protocol/planner/dispatcher cases and strict saved-model
regressions at P1, P2, P4, P16 and P32. All 88 comparable physical-write,
read-issue and response fingerprints match the original protocol baseline.
P16/P32 inference and transaction cycles match exactly. C3 also matches all
133/245 hardware profiling records, including stage stalls and traffic.

A private C4 queue-credit simplification was functionally prepared on top of
C3: 81 focused cases, seven saved-model configurations and 255 comparable trace
fingerprints pass. It has no routed measurement and is not in the live source.
Its functional success does not justify retaining C3's rejected address mux.

A private C6 trial prepares the first eligible lane per bank within each queued
slot, scoped to pipelined dual-port P≥32 fabrics. Once the head is selected,
each port's candidate mask is already one-hot, so the port priority encoder can
be removed. The original FIFO head, payload muxes, address mux and retirement
logic stay in place. This trial passes 28 focused checks, all 88 comparable
pipelined access fingerprints, and strict P16/P32 model tests at the exact cycle
targets. All profiles, register declarations/resets, module instances, parameter
initialization files and pipeline plans match the baseline; P16 hardware is
identical. It has no synthesis or routed measurement and remains private.

C7 isolates winner selection from C0 with no fanout
attribute. Its emitted logic matches the validated C6 prototype after removing
that synthesis-only attribute and normalizing diagnostic/comment source lines.
The C6 numerical, protocol and cycle evidence is reused on that basis; no fresh
C7 model simulation is claimed. C6's idle physical coordinator was stopped
before any promotion or synthesis. C7 was promoted only after C5's completed
failing route and source-hash checks. Its measured result is above.

C8 addresses C7's new queued-address critical path.
It captures one bank-equality bit per same-half lane pair alongside each write
packet on the existing acceptance edge. At P32/S4 this adds four 240-bit metadata
registers (960 bits). Winner and retirement predicates use those immutable flags
instead of recomputing equality from each slot's registered addresses. Flags
are masked by the existing remaining-lane state; reset/restart clears that
state, and packet data/flags are replaced together on acceptance, including
simultaneous retire/refill. There is no extra issue cycle, queue slot, tensor
buffer, bank, RAM port or arithmetic change. P16 takes the original path.
Fresh compilation, 28 focused cases and five strict saved-model runs at
P1/P2/P4/P16/P32 pass. All 88 protocol fingerprints and 245/133 P32/P16 profiling
records match the baseline, with exact target cycles. The only added logical
state is the four 240-bit fields; all existing register declarations/resets,
module instances, BlackBoxes, parameter initialization and pipeline plans remain
unchanged. P16 emitted hardware is identical to C0. Standard P32 synthesis and
routing use four/eight threads. Completed synthesis maps to 89,157 LUTs,
36,870 FFs, 6,874 LUTs used as memory, 196 BRAM tiles and 520 DSPs. Relative to
C7 this is 26 fewer LUTs and 944 more FFs, with unchanged BRAM/DSP counts.
The first implementation completed routing, then Vivado terminated with
SIGSEGV during its automatic methodology report, before saving the routed
checkpoint and standard timing report. Its router estimate of −0.894 ns is
not a final routed result. The preserved native stack enters the timing
engine's `sta::Search::deratedDelays`; the exact cause is unestablished.
Available memory/disk and the checked kernel journal provide no evidence of
an out-of-memory termination. A fresh isolated standard retry uses the same
RTL, constraints, directives and four/eight thread settings; the failed run
remains intact. The retry does not reproduce the crash and completes standard
routed reporting: WNS −0.891 ns, TNS −327.655 ns, 1,470 failing setup endpoints,
hold slack +0.047 ns and pulse-width slack +3.870 ns. All 145,262 routable nets
complete with zero errors. Routed utilization is 84,537 LUTs, 37,488 FFs,
196 BRAM tiles and 520 DSPs. The global worst path remains write-head bit 1 to
`memoryA_dual_14` BRAM address, with ten LUT levels and 10.123 ns delay
(1.578 ns logic, 8.545 ns routing). The following path starts at a remaining-lane
bit and reaches another BRAM address at −0.882 ns. C8 improves baseline WNS by
0.239 ns but fails the positive-margin requirement. On the worst path, the
head register itself drives six loads with 0.356 ns net delay; the following
decoder drives 840 loads with 1.304 ns net delay. Low direct register fanout
therefore does not establish that the selection cone is local or fast.

C9 moves complete per-port address/data selection before
the head mux, using C8's per-slot winners. It adds no state or issue cycle.
Fresh compilation, 28 focused cases and strict P32/P16 model tests pass, with
all 88 protocol fingerprints, all 245/133 profiling records and both cycle
targets unchanged. Register declarations/resets match C8; module instances,
BlackBoxes, initialization files and pipeline plans match C0, and P16 hardware
is identical to C0 and to the freshly passing P16 regression. After reviewing
C8's completed failing paths and checking both builds had finished, C9 was
promoted as one further structural change. Standard synthesis 4 maps to
107,308 LUTs and 36,882 FFs, with unchanged 196 BRAM tiles and 520 DSPs. The
18,151-LUT increase over C8 is a substantial cost of replicating complete
payload selection per slot. Mapped head replication is tool-managed, without
a fanout attribute. Standard implementation 8 is running; no C9 routed timing
measurement is claimed.

A private C10 comparison retains C9's per-slot port masks and validity selection
but shares payload selection through the original head packet. It changes only
the address/data mux ordering, with no new state or cycle. This investigates
C9's measured synthesis area cost. Fresh compilation, 28 focused cases and
strict P32/P16 model tests pass. All 88 protocol fingerprints, 245/133 profiling
records, exact cycle targets, state/reset declarations, module instances,
BlackBoxes, initialization and pipeline plans match the preceding validated
designs. P16 hardware is identical to the fresh +0.333 ns regression. There is
no C10 source promotion or routed implementation. A separate detached checkout
completed standard four-worker synthesis while C9 routes: 93,251 LUTs,
36,891 FFs, 196 BRAM tiles and 520 DSPs. Sharing payload selection saves 14,057
LUTs versus C9. All 67 production-source hashes match the tested C10 snapshot;
frozen inputs and all 308 initialization files are copied and hash-checked,
and FPGA identity metadata is regenerated in that checkout. Its RTL is copied
without edits. A guarded coordinator can start C10's standard implementation
only after C9 completes valid routing and fails the +0.200 ns margin target,
with all functional, resource, protected-input, source and P16 gates rechecked.
It stops that transition if C9 meets the margin. No C10 timing-closure claim
follows from this synthesis check.

The original source is `f6d2ebd362e358c5a507688dd3a10e114cd41625`; all 67
production source files match the earlier investigation baseline. The campaign
checks 46 frozen input files and protects the reference manifest, board XDC,
asynchronous-I/O Tcl and original investigation report by SHA-256.

Original evidence is under
`build/activation-memory-lut-scaling-20261106/`. New commands, source snapshots,
RTL, model logs, reports and checkpoints are under
`build/activation-memory-write-timing-20261106/`. C2's completed standard builds
use its `vivado-resumed` and `route-analysis-resumed` directories; its interrupted
initial synthesis is separately retained. C5's preflight gate records source,
model-cycle, profile and emitted-RTL comparisons before its standard build.
No constraints, model artifacts or saved references were modified, and no
device was programmed.
