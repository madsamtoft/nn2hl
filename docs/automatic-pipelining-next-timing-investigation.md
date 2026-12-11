# Latest routed timing investigation and automatic Conv replay delivery

The November 10 09:30:40 UTC build is **V11** and legally routed. Final STA
fails one setup endpoint at **−0.020 ns WNS / −0.020 ns TNS**. The remaining
violation is Conv2 snapshot selection followed by a long distributed operand
route, not read-slot initialization or the former candidate-mask reset tree.
There are also **131 passing endpoint pins below +0.200 ns** margin. This is
close to timing closure, but neither closure nor reliable margin is established.

This investigation implements **one hypothesis**: automatically capture a
complete Conv replay token in one shared elastic register before lane broadcast.
The strategy is version 12. This investigation launched no synthesis,
placement, routing, physical optimization, bitstream generation or programming,
and made no constraint change.
The only Vivado execution opened the existing checkpoint for read-only reports.
Any benefit from the new boundary remains unmeasured until the next manual build.

## 1. Final result and preserved evidence

Primary log:

```text
vivado/build/mnist_int8/p32-dual-pipeline/xc7a200tfbv484-2/ShengtengMiniTop/board/logs/build-20261110T093040-3687729.log
```

Hereafter `BOARD` denotes that directory above `logs/`. At investigation start, both
`BOARD/reports/route_timing.rpt` (11:05:44 local tool time) and
`BOARD/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_timing_summary_routed.rpt`
agreed with fresh checkpoint STA:

| Final check | Result |
| --- | --- |
| Setup WNS / TNS | **−0.020 / −0.020 ns**, fail |
| Setup failing / total endpoint pins | **1 / 158,922** |
| Hold WHS / THS | **+0.036 / 0 ns**, pass |
| Hold failing / total endpoint pins | **0 / 158,922** |
| Pulse-width WPWS / TPWS | **+3.870 / 0 ns**, pass |
| Pulse-width failing / total endpoint pins | **0 / 57,311** (57,307 on the generated clock) |
| Routed nets | **178,936 / 178,936** routable nets fully routed |
| Route errors / failed / unrouted / partially routed / node overlaps | **0 / 0 / 0 / 0 / 0** |
| Build acceptance | **Fail:** post-route setup gate; no accepted bitstream |

The router's −0.023 ns estimate is intermediate, distinct from final −0.020 ns.
`Route 35-447` still warns about congestion (primary log line 12964), but final
route verification succeeds. `route_design` completes at line 13179; the timing
gate fails at line 13248. The hook error, `impl_1` failure and
`ShengtengMiniTop_routed_error.dcp` name follow from this setup gate. They do
not imply illegal routing or a failed synthesis/tool process.

The inspected DCP is
`BOARD/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_routed_error.dcp`:

```text
SHA256 5e3190fac0a680e54c1e7deefcae4751de268323a514da8c07d5899c09fbf5a5
```

New evidence is isolated in `build/automatic-pipelining-next-timing-20261110/`:
`baseline-identity.json`, `snapshot/`, `checkpoint-reports/`, `supplement/`,
`path-summary.json`, software logs/exit files and isolated RTL emissions.
Current reports were snapshotted before production edits; the checkpoint was
hashed in place. Frozen V9/V10/V11 evidence directories were not regenerated.

During software verification, a separate build appeared at
`BOARD/logs/build-20261110T104824-3949446.log`, regenerating default RTL and
resetting the shared implementation directory. The user confirmed starting
that manual run. **This investigation did not
launch that build or any implementation command.** By the time the change was
noticed, the original error DCP had been removed, so a subsequent preservation
copy could not recover it. Its hash and complete read-only diagnostics remain;
the original binary checkpoint is no longer available at the shared path.
`external-build-changes.json` records this limitation and verifies the preserved
text snapshots. The frozen software-verified V11 RTL remains available under
`build/automatic-pipelining-v11-20261110/p32-dualtrue-pipeline1/rtl/` and matches
the initial board identity. This report analyzes the explicitly requested
09:30:40 UTC V11 run; it does not substitute the later build's evolving outputs.

`inspect.tcl` reuses the existing read-only census, then reports 200 worst
setup paths, 30 hold paths, congestion and selected destination families. Its
final optional property query used unsupported `TIMING_POINTS` and exited 1
after exporting those reports. That failure is retained in `inspection.exit`;
the successful `supplement.tcl` run (exit 0) obtains supported cell properties,
targeted historical families, net loads and a complete query below +0.200 ns.
The initial sandboxed launcher failed license discovery (exit 42); licensed
inspection used the existing installation, without installing anything.
No script opens a project, launches a run, writes a checkpoint or changes a net.

## 2. Identity and valid historical comparisons

At investigation start, the 71-file elaboration source manifest matched the
workspace and the software-verified V11 emission exactly. All active board RTL
hashes and the complete board identity matched that emission. The project-state
identity digest matched the actual RTL identity. Against verified V10, the elaboration source
deltas are only `MemoryPipelining.scala` and `BankedActivationMemory.scala`.
This is the V11 local candidate-mask ownership change documented in
[V11](automatic-pipelining-v11.md), not a new Conv implementation in the build.
The earlier reports in the V11 evidence directory inspected the **V10** DCP
(`5b5fc391…`); that document explicitly had no V11 routed result. The latest
build supplies the V11 physical baseline, rather than a second independent
V11 timing measurement.

Model/parameter hashes, quantized input, P32 dual-port geometry, four slots,
capacity 25,088, 8-bit storage, precision 32/24, Mini top, 50→100 MHz PLL and
115200 baud match V10. Both use Vivado 2026.1 build 6511674,
`xc7a200tfbv484-2`, 8/8/8 threads and the same default opt/place/pre-route
physopt/route settings. Saved requested settings match. Checkpoint early,
late and board XDC canonical hashes match the previous canonical constraints
after removing only source provenance; main-XDC timing commands also match.
Constraint/build-source identities are preserved, including `async_io.tcl`.

The selected seven memory boundaries remain read initialization, read
classification, bank eligibility, write eligibility, write command, RAM response
and response delivery: five added read cycles, two added write cycles. The
stage-control and Requantize boundaries also match V11's verified plan.

| Measurement | V9 | V10 final | Latest V11 final |
| --- | ---: | ---: | ---: |
| Legal routing | No; 16,940 overlaps | Yes | Yes |
| Final WNS / TNS (ns) | Unavailable | −3.860 / −27,540.654 | **−0.020 / −0.020** |
| Failing setup endpoint pins | Unavailable | 21,970 | **1** |
| Final WHS / THS (ns) | Unavailable | +0.047 / 0 | **+0.036 / 0** |
| Routed LUT / FF | Unavailable | 110,127 / 45,907 | 110,829 / 46,045 |
| Routed BRAM tiles / DSP | Unavailable | 197 / 520 | 197 / 520 |
| Unique control sets | Unavailable | 3,169 | 3,053 |
| Global vertical / horizontal routing use | 43.1808% / 49.9311%, illegal | 41.53% / 48.1113% | 44.7346% / 46.9499% |

For stage-separated context, V11 synthesis WNS is +2.139 ns versus V10
+1.793 ns, and V11 post-place/pre-route-physopt estimates are +0.318 ns
versus V10 post-physopt +0.018 ns. V11's synthesized worst path is a Pool
result-queue dequeue pointer → packet-last capture, not the final routed Conv
path. Synthesis maps 115,050 LUTs / 45,380 FFs. These estimates and counts do
not substitute for the final routed rows above. Actual run Tcl also matches
V10: `synth_design -top ShengtengMiniTop -part xc7a200tfbv484-2`, then default
`opt_design`, `place_design`, `phys_opt_design` and `route_design` commands.

Compared with legal V10 STA, WNS improves **3.840 ns**, TNS improves
**27,540.634 ns**, and failing pins fall **21,969 (99.99545%)**. Hold margin
decreases by 0.011 ns but still passes. LUT/FF counts increase by 702/138 even
though V11 adds no source-level registers; physical mapping and replication
are distinct from declared storage. No final quantitative V9 timing comparison
is valid. See [V9](automatic-pipelining-v9.md),
[V10](automatic-pipelining-v10.md), its
[build investigation](automatic-pipelining-v10-build-investigation.md) and
[boundary history](automatic-memory-pipelining.md).

The structural V11 benefit is measurable: four admission nets now each have
**548 loads: 546 CE and two data inputs, zero reset loads**, versus the sampled
V10 1,060-load admission net including 503 candidate-mask reset sinks. All
2,048 admission mask-clear assignments are absent from the exact V11 RTL;
128 candidate-local validity owners remain. This supports the intended cut.
The much larger whole-design timing improvement is an observed build difference,
not proof that removal of these loads alone accounts for every path's gain.

Congestion has **not uniformly decreased**. V11 still has the router's congestion
warning, effective directional levels N/S/E/W **5/4/5/4** versus V10 **4/4/5/5**.
Vertical global use increases while horizontal use decreases. Read-only
`report_design_analysis -congestion` includes *placer-final and initial-router*
estimates: level-5 regions remain, with the fabric occupying 84–86% of listed
hotspots; one northern short-wire region includes 43% Conv2 cache. These are
not final routed congestion percentages. Final utilization is 82.83% LUT and
93.62% occupied slices. Timing improved substantially without demonstrating
general congestion removal or repeatable placement margin.

## 3. Complete failing census and low-margin families

`get_timing_paths -delay_type max -slack_lesser_than 0 -nworst 1
-max_paths 1000000` yields exactly **one endpoint pin**, agreeing with final
STA. The prior census's `other` label is refined here to **Conv2 tap/snapshot
selection → physically optimized operand capture**. All other historical
failing families have zero failing pins in this checkpoint. An independent
complete query below +0.200 ns returns **132 endpoint pins**, including the
one failure; it is not a truncated sample of 132 paths chosen from more pins.
Counts attribute each pin to its worst queried path and do not double-count
alternate sources to the same endpoint.

| Family below +0.200 ns | Pins | Failing pins | Worst slack (ns) |
| --- | ---: | ---: | ---: |
| Conv2 snapshot selection → broadcast capture | 52 | **1** | **−0.020** |
| Conv2 tap → parameter ROM address | 22 | 0 | +0.026 |
| Read candidate mask preparation | 11 | 0 | +0.035 |
| Model-reset distribution → dispatcher controls | 21 | 0 | +0.082 |
| Read response/initialization → result assembly | 2 | 0 | +0.163 |
| Remaining stage controls, traversal, MAC inputs and Requantize internals | 24 | 0 | +0.082 |
| **Total** | **132** | **1** | **−0.020** |

The 24-pin remainder comprises stage-running/active capture (3), traversal
busy/output controls (8), MAC A/B inputs (7), and Requantize integer registers
(6). Full source/destination pins, logic/net delays, levels, fanout and LOCs
are in `supplement/within-0p2.tsv`; the file uses literal `\t` separators.
`path-summary.json` provides parsed records. A separate top-1000 list extends
the view beyond this margin band. There is only one *failing* family, but several
independent families could become the next failure after remapping.

Detailed representatives below omit `design_/network/executor/banked/`.
Logic/route are ns; fanout is the largest data-net fanout on that representative,
not the clock fanout or maximum anywhere in the module. Historical comparisons
are family worsts with different endpoints, not identical-route measurements.

| Family and representative start → endpoint | V10 worst | V11 worst | Levels | Logic / route | Fanout |
| --- | ---: | ---: | ---: | ---: | ---: |
| `fabric/requests_1_address_14[12]/C` → `mask_121_13/D` | −3.860 | +0.035 | 5 | 1.115 / 8.675 | 33 |
| `fabric/requests_1_address_22[2]/C` → `readPortEligible_29_1_22/D` | −3.828 | +2.767 | 2 | 0.769 / 6.509 | 16 |
| `fabric/requests_3_address_10[10]/C` → `needed_3_10/D` | +1.313 | +1.361 | 3 | 0.694 / 7.725 | 33 |
| `fabric/mask_68_16/C` → `mask_68_30/D` | −3.460 | +0.554 | 8 | 1.558 / 7.482 | 62 |
| Conv2 `windows/replayEntry/C` → lane-19 `conv/operandsValid/D` | −3.742 | +1.866 | 2 | 0.589 / 7.546 | 89 |
| Conv2 `windows/replayEntry/C` → weight-19 `ENARDEN` | −3.723 | +1.166 | 2 | 0.589 / 8.078 | 89 |
| `design_/modelReset/C` → stage-3 dispatcher queue-12 RAM `WE` | −3.593 | +0.082 | 2 | 0.589 / 8.802 | 1,237 |
| `stageRunning_6_rep__0/C` → `fabric/delivery_data_4/CE` | −3.239 | +0.220 | 9 | 1.500 / 7.945 | 256 |
| `fabric/readInitialized_3/C` → `results_3_6[7]/D` | Different attribution | +0.163 | 2 | 0.814 / 9.100 | 160 |
| Stage-5 metadata enqueue pointer → `readInitialized_2/D` | +1.250 | +2.310 | 8 | 1.493 / 6.006 | 55 |
| `fabric/readUsed_3/C` → `needed_3_0/D` | −3.578, different source | +0.298 | 2 | 0.589 / 8.923 | 146 |
| `design_/modelReset/C` → `fabric/commandFinal/D` | No equivalent targeted worst | +0.590 | 8 | 1.219 / 7.998 | 1,653 |
| `stageRunning_5_rep__1/C` → `fabric/requests_3_address_5[1]/D` | −3.216, different source | +0.641 | 2 | 0.589 / 8.607 | 115 |
| Conv2 lane-25 `requant/roundUpReg/C` → `requantizeOutputBits_data_0[4]/R` | No equivalent targeted worst | +0.613 | 10 | 2.595 / 6.261 | 7 |

Only overlapping, explicitly described V10 targeted reports support the positive
V10 `needed`/`readInitialized` entries. The original failing-family census counted
1,504 request→mask, 40 request→eligibility, 822 non-root admission→mask R,
437 candidate-feedback, 242 replay/parameter, 12,481 reset, 1,483 registered
stage-control, 150 other initialization/assembly and 4,811 other pins. None of
those categories is still a failing category as previously defined. The former
admission→mask R dependency is structurally removed; the other circuits still
exist and now pass. They were not all eliminated by inserting new boundaries.

## 4. Exact remaining physical dependency and source mapping

Worst setup path:

```text
stage_2/stage/windows/tap_reg[1]_rep__1/C
  → stage_2/stage/windows/cache/accumulator_reg_i_13__18_psdsp/D
```

Requirement 10.000 ns, data delay 9.661 ns, **1.564 ns logic / 8.097 ns route
(83.811%)**, seven levels (`LUT6=3 MUXF7=2 MUXF8=2`), skew −0.206 ns,
uncertainty 0.094 ns. The source is `SLICE_X28Y200`; selection uses
`SLICE_X15Y219` and `SLICE_X25Y202`, then crosses to `SLICE_X135Y80` and the
endpoint at `SLICE_X139Y78`. The long selection net
`cache/accumulator_reg_i_23__0_n_0` has **74 LUT6 sinks** and takes **4.705 ns**
on this path. The tap launch net has **117 sinks** (114 LUT6 selection inputs,
two LUT3 and one LUT5 control inputs) and takes 1.710 ns. Local net-load/LOC
records verify these loads rather than inferring locality from hierarchy names.

Source ownership is:

* `control/BufferedConvControl.scala:47` owns accepted tap traversal;
  lines 125–134 connect replay entry, snapshot data and tap to the cache;
  lines 172–188 expose/advance the replay identity.
* `memory/ConvWindowStorage.scala:57–63` owns the two snapshots and dynamic
  `snapshots(entry)(tap)` selection. The exact board RTL locator at line 207276
  points to this mux. A chain in emitted RTL is not its physical logic depth:
  the checkpoint has seven levels after technology mapping.
* `generator/BufferedConvStage.scala` broadcasts that selected operand and
  generates lane parameter addresses and first/endGroup/last on acceptance.
* `operators/Conv.scala:22–35,57–64` already captures accepted operands and
  aligns the one-cycle synchronous parameter response before the MAC.

The endpoint name must not be mistaken for a new architectural accumulator in
the cache. Read-only cell properties show an **FDRE with
`PHYS_OPT_MODIFIED=DSP_REGISTER_OPT`**, not a DSP primitive. Its reset is tied
to zero, Q feeds the optimized datapath, and CE is an operand acceptance net.
The source tap replica has `ORIG_CELL_NAME=tap_reg[1]`. This ties the physical
path to replay selection/delivery and the existing optimized MAC-input boundary;
its name alone does not establish a source-level register declaration.

The independent +0.026 ns parameter-address path is more purely physical:
tap[2] at `SLICE_X30Y201` → weight-15 `RAMB18_X5Y23/ADDRARDADDR[6]`, zero
combinational levels, 0.379 ns clock-to-Q and 8.823 ns routed delay, fanout 35.
Slice and BRAM coordinates use different grids. Another tap→weight-28 path has
9.231 ns routing. Adding a Boolean pipeline solely to reduce logic levels
cannot explain an improvement for those paths.

Other ownership and existing cuts:

| Family | Chisel owner / existing boundary | Physical interpretation |
| --- | --- | --- |
| Candidate address/mask | `memory/BankedActivationMemory.scala:216–264`; saved request → eligibility → candidate | Priority/address/row equality still shares distributed wires; +0.035 ns is little margin |
| Eligibility and initialization | same file, lines 87–90,162–180,372–388 | Registered request and classification cuts work; worst address→eligibility is now +2.767 ns |
| RAM response assembly | same file, lines 319–367; physical return capture → assembly → delivery | +0.163 ns path starts at initialization control; routing dominates despite two LUT levels |
| Write command/completion | same file, lines 430–560; slot candidates → command → registered completion → retirement | No failing endpoint; worst matched command destination +0.590 ns; no new write stage justified |
| Request admission | same file, lines 390–410; slot request capture and registered initialization | Four reduced 548-load capture enables remain; no candidate-mask reset distribution |
| Conv replay/parameters | `control/BufferedConvControl.scala`, `generator/BufferedConvStage.scala`, `operators/Conv.scala` | Snapshot selection still shares a cycle with distributed operand delivery; parameter address wires independently tight |
| Requantize/results | `generator/StageScheduler.scala:39–59`, `operators/Requantize.scala:41–82`, lane result queues in `BufferedConvStage` | Existing output cut retains arithmetic; output capture worst +0.613 ns, overall output-register control +0.421 ns |
| Reset/stage control | `top/FPGATop.scala:38–48`, `generator/BankedModelExecutor.scala:102–118` | High-fanout reset/control still has little margin; no new reset architecture or exceptions proposed |

Hold's worst path is stage-1 lane-13 MaxPool `maximum[0]/C` → result-13
distributed-RAM data input: +0.036 ns, zero levels, 0.196 ns total
(0.141 logic / 0.055 route). Hold passes for every endpoint; no evidence
establishes a new candidate initialization/ownership hold failure. Passing hold
does not demonstrate that the next added stage needs no hold repair.

## 5. The one selected implementation hypothesis

**Capture the complete selected replay token once, before distributed lane
delivery.** A register per lane after the same shared selection would retain the
measured selection→74-load long-wire→capture dependency. One shared token gives
the placer a low-load destination for the *complete* snapshot selection; the
registered operand then drives the distributed existing lane input registers.
Selection and broadcast no longer have to fit in the same interval. Token tap,
group and position also separate snapshot traversal ownership from parameter
delivery. This is a physical localization hypothesis, not a prediction that
every register will be placed next to the cache.

`MemoryPipelining.replayPlan` reuses the existing result-delivery 128-bit budget
for **both** active consumers × operand width and snapshot taps × operand width.
Both must select, and pipelining must be enabled. The rule uses actual active
scalar instances, tap count and bit width: no model name, P32 equality or new
public option. Examples: 32×8-bit consumers with 288 taps select; 16×8-bit
consumers or a nine-tap 8-bit snapshot do not; eight 32-bit consumers with nine
taps select. For saved MNIST, only Conv2 at P32 selects. Conv1 and P16/scalar
retain their previous delivery.

The token stores operand, tap, group, position and one valid bit. Payload has
no reset; reset cancels validity and the existing acceptance mask. It has no
forward bypass. Empty or fully consumed state can load one new token; a full
stalled token holds all identity/data. A lane accepts at most once per token.
Final lane acceptance permits simultaneous replacement, retaining one token
per cycle when all consumers are ready. Snapshot traversal advances only on
token capture; snapshot storage can then be recycled because its complete data
is owned by the token. No row-cache, snapshot allocation or RAM-port redesign
is involved.

The producer's tap now drives snapshot selection and token capture; the token's
separate tap register drives parameter/control consumers. This separates the
two physical consumer regions instead of giving the original tap another set
of lane-local copies. It can improve the nearly critical parameter routes too,
but their new wire delays cannot be predicted from this separation.

Lane parameter ROM reads are still enabled on that lane's actual core input
acceptance and use the **token's** group/tap. Thus parameters still arrive one
cycle after the matching operand; registered metadata does not run ahead of its
activation under independent stalls. Existing Conv parameter-response holds,
first/endGroup/last checks, result addressing, write commit and two-buffer
barriers remain. Stage drained additionally requires an empty replay token.
An active stable-stream assertion covers the whole token. No assertion was
removed or weakened.

Version-12 `replay_delivery` metadata reports each Conv stage's actual instances,
taps, width, snapshot/broadcast bits, selected `conv-replay` boundary and added
unstalled latency. Memory depth/read/write latencies continue to describe the
memory fabric only. Python validates emitted geometry/order/latency without
reimplementing the Scala selector. `PIPELINING=0` elaborates no new state.

No second hypothesis is implemented: no candidate address copies, memory
redesign, reset replication, arithmetic edit, parameter-ROM pipeline, physical
directive or constraint change. In particular, adding an independent parameter
address register would require another alignment/acceptance design. The shared
token addresses the demonstrated failing operand dependency; the next route
must show whether parameter routing and the other small margins also suffice.

## 6. Software verification and cycle measurements

The completed software runners are `verify.sh` and `verify-final.sh` in the
evidence root. They execute tests and Chisel elaboration only. Trusted saved
references were not regenerated. `collect-results.py` checks completed logs,
cycle/traffic results, generated RTL and preserved-source/evidence hashes;
`final-audit.log` exits zero.

| Executed check | Result |
| --- | --- |
| Production `sbt compile`, initial and final | PASS, exit 0 |
| Focused planner/structure and lane broadcast/reset tests | **8 PASS**: six planner cases, including 40 CHIRRTL elaborations, and two independent-lane broadcast cases |
| Final repeat of independent-lane broadcast/reset tests | **2 PASS**, exit 0; includes selected P32, partial last group, output stalls and cancellation/restart |
| Memory/controller/generator/execution regression | **255 PASS across 11 suites**, exit 0 |
| `make test-operators` | **95 PASS across 14 suites**, exit 0 |
| Strict saved-reference MNIST | **9 configurations PASS**, one unchanged integer vector each, legacy mode off, assertions enabled, precision 32/24 |
| Isolated Mini board RTL elaboration | **9 configurations PASS**, exit 0; no vendor implementation |
| Version-12 metadata, register/connectivity and initialization audit | **PASS** for all nine emissions |
| Disabled RTL equivalence | **PASS** at P1/P4 scalar, P16 scalar/dual and P32 dual |
| Enabled unselected P16 RTL equivalence | **PASS** for scalar and dual layouts |
| Disabled cycle equivalence | **PASS** at P32 dual and P16 scalar/dual |
| Protected source/artifact audit | **PASS**: all 74 previously protected files and unrelated production sources remain unchanged; preserved text snapshots retain their original hashes |

The 11 regression suites are `memory.BankedActivationMemorySpec`,
`generator.BankedReadDispatcherSpec`, `model.ParallelExecutionSpec`,
`model.ParallelConvSpec`, `model.SequentialExecutionSpec`,
`generator.SchedulingPlanSpec`, `generator.DirectMemoryReadSpec`,
`operators.ParameterAddressSpec`, `memory.TensorMemoryTest`,
`controller.PoolAddressSpec` and `controller.ReadLayoutSpec`. All suites ran
nonzero tests, with no failures, cancellations, ignored or pending cases.
Focused repeats overlap this coverage; counts are not summed as unique tests.
The regression command completed normally in 47 minutes, 9 seconds.

The strengthened P32 independent-lane fixture has 20 taps and 33 output channels,
so the new boundary is actually selected and its last channel group is partial.
It holds lane zero while the other lanes accept exactly once, stalls result
writes, cancels a partial broadcast, changes input values and restarts. A
test-only probe confirms a pending replay token during the selected stall.
The P4 counterpart retains direct delivery. Existing snapshot/reset, delayed
response, parameter-response holding, final acceptance, physical commit and
registered-stage-control tests retain their assertions. No trusted model,
operator arithmetic, constraint, cleanup implementation or timeout was changed.

The full active RTL/initialization comparison removes **only source-location
comments and line numbers in assertion diagnostics**. Hardware expressions,
assertion conditions/messages and RAM initialization remain compared. Seven
configurations are identical. In each enabled P32 layout the **only changed
module body is `BufferedConvStage_1`**, the Conv2 stage; all other modules,
including the activation fabric and arithmetic, compare equal. This is finite
generated structural equivalence, not a formal proof over all geometries.

Each selected P32 emission contains exactly **27 new declared token bits**:
8 operand, 9 tap, 1 group, 8 position and 1 valid. Only valid resets; the 26
payload bits are owned by validity. This is pre-synthesis storage, not a mapped
FF count. All 32 Conv2 core inputs use the registered operand, first/endGroup
use registered tap, and all four payload fields capture from the same window
token. There is no operand forward bypass. Metadata selects only stage 2, adds
one Conv delivery cycle and leaves every memory/stage-control/result plan
otherwise unchanged. Unselected emissions contain zero replay register bits.

### Measured cycles and physical transactions

| Configuration | V11/baseline inference cycles | V12 inference cycles | Delta | V12 transaction cycles |
| --- | ---: | ---: | ---: | ---: |
| P32 dual, enabled | 154,753 | **154,754** | **+1 (+0.000646191%)** | 154,795 |
| P16 dual, enabled | 295,326 | 295,326 | 0 (0%) | 295,388 |
| P16 scalar-bank, enabled | 306,946 | 306,946 | 0 (0%) | 307,009 |
| P1, enabled | 4,701,000 | 4,701,000 | 0 (0%) | 4,701,797 |
| P2 scalar-bank, enabled | 2,351,700 | 2,351,700 | 0 (0%) | 2,352,108 |
| P4 scalar-bank, enabled | 1,174,308 | 1,174,308 | 0 (0%) | 1,174,517 |
| P32 dual, disabled | 153,153 | 153,153 | 0 (0%) | 153,187 |
| P16 dual, disabled | 294,210 | 294,210 | 0 (0%) | 294,268 |
| P16 scalar-bank, disabled | 305,161 | 305,161 | 0 (0%) | 305,219 |

V11 supplies the six enabled baselines. Disabled baselines are retained V10
results, whose disabled RTL also matched V11. The P32 enabled transaction count
also increases by one, from 154,794. Conv2 alone increases from **113,354 to
113,355 stage cycles**; the other six stage cycle counts are unchanged. There
is no per-tap bubble: the model accepts 112,896 Conv2 inputs per lane with just
the one initial additional stage cycle.

Every recorded memory measurement, including physical reads/writes, peak slot
occupancy and final enqueue→complete latency, equals its baseline in all nine
configurations. P32's seven execution stages retain **69,934 physical reads and
47,188 physical writes**, plus 784 unchanged initial loading writes. Stage
read/write/stall/conflict counters are unchanged apart from Conv2's one cycle.
`model-results.json`, `scala-results.json`, `rtl-inspection.json` and
`protected-integrity.json` contain the complete checked records. Measurements
are tensor-level simulation, not UART/board latency or achieved clock frequency;
one saved vector per configuration is not exhaustive numerical equivalence.

The Python suite has completed: **210/211 pass, exit 1**. The sole failure is
the unchanged `test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion`
30-second timeout. Existing system PyYAML is exposed through `PYTHONPATH`;
no package was installed. This failure remains a separate incomplete software
gate, regardless of the Scala/model results. The focused identity tests pass.
Consequently the **complete software gate remains incomplete**, despite passing
all listed hardware/model/RTL checks. No longer cleanup timeout or diagnostic
rerun has been substituted for the official failing test.

## 7. Expected benefit, uncertainty and next manual build

The expected structural benefit is splitting snapshot selection from distributed
operand capture, with only one complete token rather than broad register
replication. Its expected initiation interval is one cycle. Added latency and
whole-model cycle effects must be measured separately; queueing can also change
snapshot overlap. No numerical routed-slack benefit is claimed.

The next manual build must verify that the register survives optimization in
an effective location and that the new mux→token and token→lane/parameter paths
both pass. Existing DSP register optimization can move or duplicate storage.
Extra enable/valid/clock loads and short paths can change placement, congestion
and hold repair. The +0.026 ns parameter, +0.035 ns candidate, +0.082 ns reset
and +0.163 ns response margins remain independent risks. One successful route
with negligible positive WNS would still give weak evidence for reliable
100 MHz margin.

Existing signoff reports remain visible: methodology has LUT-driven async reset,
298 RAM output-register warnings, control-set pressure and RAM-retargeting
advisories. DRC records CFGBVS, DSP pipeline and capped RAM async-control warnings;
the report has no errors. The existing UART first-stage CDC-1/reset CDC-9 findings,
excepted asynchronous I/O and clock-coverage treatment require the same board
review as before. No constraints were changed to silence them.
`check_timing` reports zero missing register clocks, unconstrained internal
endpoints, multiple clocks or combinational/latch loops. Its I/O coverage lists
RESET without input delay and the false-pathed UART RX/TX ports; those findings
are retained rather than counted as new internal setup failures.

Run from the repository root, manually, after reviewing software results.
This command was **not executed** here; isolated paths preserve the failed V11
project and generated RTL:

```bash
source .venv/bin/activate
source /mnt/games/Xilinx/2026.1/Vivado/settings64.sh
export XILINXD_LICENSE_FILE=/home/mads/.Xilinx/Xilinx.lic
export PATH="/home/mads/.sdkman/candidates/sbt/current/bin:$PATH"
next_pipeline_root="build/automatic-pipelining-next-manual-$(date -u +%Y%m%dT%H%M%S)-$$"
make fpga-build MODEL=mnist PARALLELISM=32 DUALPORT=true PIPELINING=1 \
  FPGA_RUNTIME=native \
  FPGA_VIVADO_LINUX=/mnt/games/Xilinx/2026.1/Vivado/bin/vivado \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8 \
  FPGA_RTL_DIR="$next_pipeline_root/rtl" \
  FPGA_BUILD_ROOT="$next_pipeline_root/fpga"
```

Keep timing acceptance enabled. Require legal routing, final setup/hold and
pulse-width reports plus constraint/CDC/DRC review; prefer useful positive setup
margin (the prior investigation suggested at least +0.200 ns). The current
evidence establishes the V11 setup failure and the rationale for one next
automatic boundary. It does not establish V12 timing closure or physical support.
