# MNIST P=16 routed timing investigation

Initial investigation date: 2026-10-30. Initial investigation only: no RTL, Scala, XDC, clock,
protocol, pipeline, implementation setting or device-state changes were made.

**Follow-up status (2026-10-31):** Post-route Explore closes setup timing at
**+0.028 ns WNS / 0 TNS**, with unchanged resources and constraints. See
[section G](#g-post-route-physical-optimization-experiment--2026-10-31) for the
experiments, acceptance evidence and preserved checkpoint.

## A. Executive summary

The retained P=16 implementation does fail synchronous setup timing, but the
**final saved static timing summary reports WNS/TNS −0.019/−0.019 ns**, with
**one failing setup endpoint out of 86,191** and **two reported failing setup
paths** (opposite data transitions through the same physical cell/net chain). The requested −0.026/−0.026 ns
numbers occur in the same run's **router estimated timing**, not its subsequent
`report_timing_summary`. These are different timing analyses of the same run;
neither should be silently substituted for the other.

The final report's worst path is:

```text
design_/network/executor/banked/fabric/requests_3_address_3_reg[2]
  → bank decode / lane eligibility
  → bank candidate reduction / circular slot arbitration
  → selected row mux
  → design_/network/executor/banked/fabric/memoryB_bank_6/ram_reg/ADDRBWRADDR[4]
```

It is a **routing-dominated synchronous fabric read-address path**: 9.445 ns data
delay, comprising 7.877 ns routing (83.399%) and 1.568 ns cell delay, through eight
LUT levels. The logic belongs to `BankedActivationMemory`, rather than a convolution
snapshot pipeline. The most likely immediate limitation is the physical spread
and routing load of the bank eligibility/arbitration/row-selection cone at P=16.
The evidence supports physical sensitivity plus meaningful combinational selection
depth; it does not prove that a particular snapshot optimization caused this.

The smallest first experiment is isolated post-route physical optimization of a
copy of the failing design, with the unchanged constraints and explicit before/after
timing checks. No such correction or experiment was executed here.

## B. Implementation identity and timing evidence

Paths below are repository-relative. Define:

```text
B16 = vivado/build/mnist_int8/p16/xc7a200tfbv484-2/ShengtengMiniTop/board
B8  = vivado/build/mnist_int8/p8/xc7a200tfbv484-2/ShengtengMiniTop/board
E   = build/mnist-p16-timing-investigation
```

### Provenance

Current HEAD: `fce69792d4e12d96481c995906e20bfafeaaae5f` (`Benchmarking`).
The pre-existing working-tree modification is `notes/BENCHMARK.md`; it was preserved.
All P=16 `elaboration.json` source hashes match current production/build sources.
The same source set also matches commit
`f6ba36186052067b6d51dda8e759690c54198241`; the manifest records content hashes,
not an originating Git commit, so the precise build-invocation commit is not
independently recorded. Content compatibility with current HEAD is verified.

| Identity | Verified value |
|---|---|
| Model / P | `mnist_int8` / **16** |
| Top / part | `ShengtengMiniTop` / `xc7a200tfbv484-2` |
| Tool | Vivado 2026.1, Linux build **6511674** |
| Clock | 50 MHz primary, PLL-generated **100 MHz**, 10 ns execution period |
| Activation configuration | Scalar banks, `dual_port_activation=false`; **four request slots** |
| Input / UART | Quantized / 115200 baud |
| Fractional precision | Requantize 32, Softmax 24 |
| Implementation | Vivado Implementation Defaults; two worker threads; pre-route physical optimization enabled |
| Project signature | `274721dce0c8dae417894bb5b5a492687926b7783cff7875d81a0019168d177a` |
| RTL identity SHA256 | `0a17aaa0eaeb452689feb0dba50a81f7613b7deed460434d7ddf4fd0ea0fdb3d` |
| Model JSON SHA256 | `1a6a8bc7944de5ec6f1965224acc5bc96d3932c5fe2ea3c1745f28435818ee77` |
| Generated SV SHA256 | `845a531929bbf052355f4234a4e03d3ea7c199353b50b77415f33eb2f51e008f` |
| Board XDC SHA256 | `127e2826fdec1e8cd183ea37f7321616f5c3c87c4072c8046172003d287edc16` |
| Production async Tcl SHA256 | `d525b378d56629592f6f277e407f464125efea7f425efe4dccf727284b9c6be8` |

Generated sources: `generated/fpga/mnist_int8/p16/{ShengtengMiniTop.sv,
FpgaClockGenerator.v,ParameterMemory.v}`; metadata: `identity.json`,
`elaboration.json`, `input-config.json` in that directory. All 70 saved source hashes, all 212 initialization hashes and 240 registered
project inputs were checked. Full source, model,
parameter, initialization and project-input identities are retained in
`E/provenance.json`. Recomputing the saved project signature from all registered
input bytes and settings gives an exact match. Generated RTL hashes also match.
No selected-input or constraint mismatch was found.

**There is no P=16 `B16/post_route.dcp` or accepted build receipt.** The route-post
timing gate failed and Vivado preserved its diagnostic checkpoint at:

```text
vivado/build/mnist_int8/p16/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_routed_error.dcp
SHA256 f8c0fba2e148e779a4165da9bc1ba6c182fac53c840f65b6ef01319822b15ed8
```

This is the appropriate retained routed design, not the placed or synthesized DCP.
`B16/project-state.tcl` and `requested-inputs.tcl` retain configuration despite
absence of a success receipt. The implementation log ends with the timing gate
failure and checkpoint export. This was not an accepted bitstream build.

Original evidence:

- `B16/reports/route_timing.rpt`: final routed max/min summary, dated 18:53:01 UTC.
- `B16/project/nn_mnist_int8.runs/impl_1/ShengtengMiniTop_timing_summary_routed.rpt`.
- `B16/project/nn_mnist_int8.runs/impl_1/runme.log`: router estimates, congestion,
  timing gate and diagnostic checkpoint.
- `B16/logs/build-20261030T172958-16647.log`: supervising build log.
- `B16/reports/route_{utilization,methodology,cdc,check_timing,clocks,exceptions}.rpt`.
- Active board XDC: `vivado/constraints/artix7_200t_mini.xdc`; late loader:
  `B16/async-constraints.tcl` → `run_hook.tcl` → `vivado/clocking/async_io.tcl`;
  Clocking Wizard generated constraints live below `B16/clock_ip/`.

### Worst setup path

All hierarchy names in the following table have prefix
`design_/network/executor/banked/fabric/`.

| Quantity | Value |
|---|---|
| Launch register | `requests_3_address_3_reg[2]`, FDRE, `SLICE_X143Y72` |
| Capture pin | `memoryB_bank_6/ram_reg/ADDRBWRADDR[4]`, RAMB18E1, `RAMB18_X7Y37` |
| Domain and path group | `clk_out1_nn2hl_clock_wizard` on both ends |
| Analysis | Setup, slow process corner; 10.000 ns requirement |
| Data path | 9.445 ns |
| Cell / routed net delay | 1.568 / 7.877 ns |
| Logic levels | 8: LUT3 ×1, LUT4 ×2, LUT5 ×1, LUT6 ×4 |
| Arrival / required time | 7.570 / 7.551 ns |
| Launch / capture clock insertion | −1.875 / −1.401 ns |
| Clock pessimism correction | −0.463 ns |
| Net clock skew | **+0.011 ns**, slightly favorable |
| Clock uncertainty | 0.094 ns |
| Endpoint setup requirement | 0.490 ns |
| Slack | **−0.019 ns** |

Check: `10 + 0.011 − 0.094 − 0.490 − 9.445 ≈ −0.018 ns`; the
1 ps rounding difference is from printed precision. Absolute negative insertion
values include PLL phase compensation and are not evidence of a clock error.

### Complete data-path breakdown

Cumulative values use the timing report's clock-relative coordinate, beginning at
launch clock arrival −1.875 ns. Cell names below use `m/` for `memoryB_bank_6/`.
The complete launch/capture clock trees are in the timing reports.

| Element | Cell/net type; fanout for nets | Increment ns | Cumulative ns |
|---|---|---:|---:|
| `requests_3_address_3_reg[2]/C` | FDRE launch clock | — | −1.875 |
| `requests_3_address_3_reg[2]/Q` | FDRE C→Q | 0.379 | −1.496 |
| `m/ram_reg_i_307__4_2[2]` | Routed net, 32 | 1.393 | −0.103 |
| `m/r_6_3_i_31/O` | LUT5 | 0.115 | 0.012 |
| `m/_chosen_T_864[3]` | Routed net, 6 | 0.854 | 0.866 |
| `m/ram_reg_i_292__1/O` | LUT4 | **0.285** | 1.151 |
| `m/needed_3_1_reg` | Routed net, 14 | 0.786 | 1.937 |
| `m/ram_reg_i_182/O` | LUT6 | 0.264 | 2.201 |
| `m/candidates_6__0[3]` | Routed net, 5 | 1.092 | 3.293 |
| `m/r_6_3_i_17/O` | LUT6 | 0.105 | 3.398 |
| `m/r_6_3_i_17_n_0` | Routed net, 1 | 0.364 | 3.762 |
| `m/r_6_3_i_5/O` | LUT3 | 0.105 | 3.867 |
| `m/readHead_reg[0]` | Routed net, 28 | **1.432** | 5.299 |
| `m/ram_reg_i_222__2/O` | LUT6 | 0.105 | 5.404 |
| `m/ram_reg_i_222__2_n_0` | Routed net, 1 | 0.456 | 5.860 |
| `m/ram_reg_i_96__6/O` | LUT6 | 0.105 | 5.965 |
| `m/memoryA_bank_6_io_readRow[1]` | Routed net, 4 | 0.509 | 6.474 |
| `m/ram_reg_i_22__22/O` | LUT4 | 0.105 | 6.579 |
| `m/ram_reg_i_22__22_n_0` | Routed net, 1 | 0.991 | 7.570 |
| `m/ram_reg/ADDRBWRADDR[4]` | RAMB18E1 capture address | 0 | 7.570 |

The slowest **combinational** cell is `ram_reg_i_292__1` (0.285 ns); including
sequential launch arcs, FDRE C→Q is 0.379 ns. The slowest net is the LUT-driven
`readHead_reg[0]` alias, 1.432 ns and 28 sinks; its name does **not** mean a
register intervenes in this path. The launch address net is also expensive:
1.393 ns, 32 sinks. There are no data-path BUFs, carry chains, DSPs or MACs here.
Net fanout alone does not establish capacitive load or excessive buffering.

Cell locations travel from X143/Y72 through X143/Y91, X140/Y88, X120/Y87,
X91/Y82, X92/Y81, X108/Y88, X108/Y90 and X114/Y90, then to a BRAM column.
The westward traversal and return east indicate spread across the fabric. SLICE
and BRAM coordinate systems differ; their raw coordinates are not a physical
Manhattan distance. A routing detour relative to the shortest legal route is not
proved by these coordinates alone.

### Failing paths and nearby paths

The reopened checkpoint's `E/p16_failing.rpt` explicitly reports **two** negative
setup paths with the 10,000-path limits not reached. Both have the same startpoint,
endpoint, eight LUTs and routed nets, but opposite data transition senses through
the cone and at the endpoint. This is one physical chain with two timing path
variants, not a deduction from WNS=TNS. Both are −0.019 ns. The next two reported
paths, from address bit 3 to the same endpoint, have +0.013 ns slack and share the
arbitration/row-selection cone. Other nearby paths include write-head to bank-A8
and bank-B8 address pins at +0.028 ns, bank-A6 read address at +0.041 ns, bank-A11
at +0.042/+0.058 ns, and bank-A15 write address at +0.059 ns. The first 20 paths
span −0.019 through +0.066 ns. Optimizing only one net may expose another
near-limit endpoint; preserving hold and all endpoints matters.

### Coverage, congestion and clock checks

The saved final summary has WHS +0.058 ns, zero hold failures; WPWS +3.870 ns,
zero pulse-width failures. `check_timing` reports zero no-clock, multiple-clock,
generated-clock, unconstrained-internal-endpoint and loop problems. External
asynchronous/reset coverage and the UART CDC warning remain separate review items;
they do not describe this same-clock FDRE-to-BRAM setup failure. No exception is
justified for this functional address path.

The router reports zero failed/unrouted/partially routed nets and zero overlaps.
Global vertical/horizontal routing utilization is 17.06%/22.62%, but local congestion
is much higher: north 88.92%, south 92.79%, east 93.08%, west 91.77%. Effective
congestion levels are 4/1/5/5 respectively. These are router hotspot indicators,
not proof that a particular critical net traverses each hotspot; tile coordinates
cannot be directly equated to SLICE coordinates. Low global utilization does not
exclude local routing pressure.

Pre-route `phys_opt_design` was invoked, then explicitly **skipped setup
optimization** because estimated WNS was +0.098 ns. No post-route physical
optimization appears before the failing route-post hook. This matters more than
simply observing `PHYS_OPT=1` in the configuration.

## C. Mapping the circuit to Chisel

Hierarchy: `ShengtengMiniTop` → `design_` (`FPGATop`) → `network` →
`executor` → `banked` (`BankedModelExecutor`) → `fabric`
(`BankedActivationMemory`) → `memoryB_bank_6` (`ActivationBank`). Vivado optimization
moves shared fabric logic under the bank hierarchy; that does not make every LUT
an original `ActivationBank` expression.

Relevant Scala:

- `src/main/scala/generator/BankedModelExecutor.scala:46–47`: creates the fabric
  with **queueDepth=4**. The fabric's standalone default `max(4,2*P)` is not used.
- `src/main/scala/memory/BankedActivationMemory.scala:23–26`: bank match.
- Lines 73–78: read pointers, registered requests and lane-needed state.
- Lines 114–119: eligible lanes, lowest-lane one-hot priority and local address mux.
- Lines 129–137: slot validity, circular oldest-slot priority, selected address.
- Lines 139–143: registered response-routing metadata.
- Lines 164 and 176–183: clear issued lanes; install accepted requests.
- Lines 285–290: drive physical bank read/write ports.
- `src/main/scala/memory/ActivationBank.scala:21–24`: synchronous RAM read and
  one-cycle read-valid; lines 31–44: bank is low address bits, row is upper bits.

Generated `ShengtengMiniTop.sv` anchors:

- Line 174: `module BankedActivationMemory`.
- Line 13761: `requests_3_address_3[3:0] == 4'h6` bank decode.
- Lines 13788–13805: `_chosen_T_864` is the bank-6/slot-3 eligible-lane vector;
  `chosen_27` is its one-hot priority encoding.
- Lines 13806–13821: local selected address terms for all 16 lanes.
- Lines 14157–14176: `candidates_6`, `afterHead_6`, `selected_6`.
- Lines 14177–14184: selected slot address mux, `grantAddress_6`.
- Line 38530: physical bank A read-row connection (shared read-row signal also
  drives bank B); module at lines 1–62 shows synchronous read storage.

The exported routed netlist `E/p16_routed.v` provides a more precise mapping:

| Timed LUT | Routed netlist line | Observed function / source association |
|---|---:|---|
| `r_6_3_i_31` | 210930 | INIT `00000080`; address-bank bits plus needed qualifier produce `_chosen_T_864[3]`; eligibility, Scala 116 |
| `ram_reg_i_292__1` | 212545 | INIT `FFFE`; OR of eligible lanes 0–3; slot eligibility reduction, Scala 129 |
| `ram_reg_i_182` | 211940 | INIT `AAAAAAAAAAAAAAA8`; combines lane groups and validity into `candidates_6__0[3]`; Scala 129–131 |
| `r_6_3_i_17` | 210895 | INIT `00000000000B0B0B`; combines candidates and head-dependent eligibility; circular priority, Scala 132–133 |
| `r_6_3_i_5` | 211022 | INIT `15`; factored circular selection term, output alias `readHead_reg[0]`; Scala 133–135 |
| `ram_reg_i_222__2` | 212373 | INIT `4F4F4F4F4F4F4F44`; combines selector terms and `address_24[5]`; selected address, Scala 135 |
| `ram_reg_i_96__6` | 215880 | INIT `AEFFAEAEAEFFAEFF`; further slot/address combination, output `memoryA_bank_6_io_readRow[1]`; Scala 135, 288 |
| `ram_reg_i_22__22` | 212454 | INIT `F780`, `OPT_MODIFIED=RETARGET`; read-row plus RAM-control/reset side inputs to physical BRAM address; inferred synchronous RAM port |

The BRAM instance at netlist line 211836 connects the last LUT to
`ADDRBWRADDR[4]`. `READ_WIDTH_B=9` and three least-significant address pins tied to constants explain why
logical row bit 1 is physical BRAM address pin 4. Row bit 1 is logical tensor
address bit 5 at P=16. The final LUT is an inferred RAM-address control gate;
its presence does not imply a source-level extra arbitration stage or an explicit
Chisel address pipeline. Reset is a side input there, not the launch signal of
the violating path. The LUT INIT values and connectivity establish the mapping;
semantic names alone would not.

The launch signal is **slot 3, lane 3, logical-address bit 2**. At P=16 this is
one of four bank bits, not a row bit. It changes when a new accepted request
fills that slot. It affects whether lane 3 participates in bank 6, and therefore
which request/row wins. This is a control dependency from bank decode to selected
row, not a bit-2 wire connected directly to RAM address bit 4.

A bank picks its lowest eligible lane per reserved slot, then the oldest eligible
slot relative to the circular head. It issues that row and records the return
slot/mask for the next-cycle RAM response. Only response delivery is FIFO; banks
can serve different slots independently. The address and grant must agree at the
RAM sampling edge. Registering the address alone would mismatch the issue and
return bookkeeping. The current protocol requires this combinational path in the
same issue cycle; it is not a valid multicycle exception.

Optimized names such as `needed_3_1_reg` and `readHead_reg[0]` are aliases on
combinational nets in the timed cone. Source-level functional mapping above is
supported by RTL annotations; exact one-to-one correspondence of every optimized
LUT to a single Scala expression is not warranted after logic factoring.

## D. P=8 comparison and cause assessment

The retained P=8 build reports **+0.182 ns**, TNS 0, rather than the supplied
+0.320 ns. No +0.320 ns result is used as a matched baseline here. Its source
manifest matches commit `1dc9a6b2508b2901ba8cb5c079d057ad411dd9a6`.
Relative to P=16, `BufferedConvControl.scala` and `ConvWindowStorage.scala` have
different saved source hashes. The arbitration source itself is unchanged.
Both project signatures recompute successfully; both RTL sets match their own
identities. This validates the retained runs separately, not a controlled P sweep.

| Metric | Retained P=8 | Retained P=16 |
|---|---:|---:|
| Final saved WNS / TNS ns | +0.182 / 0 | −0.019 / −0.019 |
| Worst launch | slot 2, lane 0, address bit 0 | slot 3, lane 3, address bit 2 |
| Worst capture | bank B7, RAMB36 ADDRBWRADDR[14] | bank B6, RAMB18 ADDRBWRADDR[4] |
| Data / logic / route ns | 9.232 / 1.465 / 7.767 | 9.445 / 1.568 / 7.877 |
| LUT levels | 7 | 8 |
| Worst-path launch-net fanout | 23 | 32 |
| LUTs | 17,798 (13.30%) | 52,572 (39.29%) |
| Registers | 11,340 | 20,792 |
| BRAM tiles | 145 (39.73%) | 165 (45.21%) |
| DSPs | 152 | 280 |

The same **functional path class** already limits P=8: request bank decode to
fabric-selected BRAM row. The exact physical path/register/endpoint differs.
P=16 doubles lanes per local selection and banks, increases address bank decode
from three to four bits, and increases arbitration/broadcast wiring. Slot selection
remains four-wide. The measured worst-path delta is +0.213 ns data delay
(+0.103 cell, +0.110 route), while skew improves about 0.012 ns. This accounts
for the roughly 0.201 ns slack loss on these reported paths. It is not a per-net
controlled comparison: endpoint BRAM type, placement and source revisions differ.
The evidence supports wider arbitration and increased physical pressure as
contributors, but cannot separate their effects from changed placement or the
other source differences. No reset, enable, parameter-bank or snapshot signal is
on the identified worst data path.

The final miss is only about 0.2% of the clock period and 0.24% of its routing
delay. Small physical changes could recover it. Eight LUT levels are nevertheless
a real combinational dependency; a passing variation would establish closure only
for that retained implementation, not robust margin across future builds.

## E. Smallest corrections, ranked

These are proposals, not measured improvements or executed changes. Keep clocks,
XDC, reset, memory semantics, snapshot ownership, MAC acceptance, lane masks,
final write completion, and verification/profiling separation unchanged.

| Rank | Candidate and location | Expected effect / resources | Risk and cycles | Required verification |
|---|---|---|---|---|
| 1 | Isolated **post-route physical optimization** using the existing routed error DCP; future flow hook in `vivado/scripts/project.tcl` must run before timing acceptance | Target long critical routes and local placement; 19–26 ps recovery is plausible, unmeasured. No RTL resources; physical replication may add LUTs/FFs | Lowest functional risk; no intended latency/cycle changes. Can move the worst path or worsen hold | Reopen clone, verify supported 2026.1 `phys_opt_design` help, run one supported post-route routing/cell optimization, preserve new DCP, repeat max/min/pulse-width/coverage/route/DRC checks under identical constraints; functional simulation if logic transforms are used |
| 2 | Combinational circular-selector simplification at `BankedActivationMemory.scala:131–135`: direct per-slot oldest-winner equations, sharing prefix eligibility, instead of two priority encoders plus fallback mux | May remove/rebalance a candidate→selected level and lower winner-net span; zero added registers, LUT delta unknown until synthesis | Moderate logic risk: preserve wrap, empty slots and simultaneous FIFO events exactly; no intended cycle changes | Focused banked-memory tests at P=8/16 with four slots, wrap/conflict/duplicate/stall/reset cases; strict MNIST node/model verification; equivalent routed timing/utilization comparison |
| 3 | Local **combinational** bank-decode/eligibility replication near consumers at `BankedActivationMemory.scala:114–119,131–135`, informed by the 32-sink launch net and 28-sink winner cone | Reduce load/span if placement honors localization; potentially more LUTs, zero pipeline registers. Benefit unknown; synthesis can merge copies | No intended cycle changes; area/congestion can worsen. Mere duplicate Scala wires do not guarantee physical copies; inspect mapped result before retaining | Same arbitration and strict model checks; prove mapped fanout/location change and measure routed slack/hold/resources with identical inputs |

Option 3 is conditional on confirming useful physical separation of loads; prefer
tool-driven critical-cell replication within option 1 before adding source structure.
No quantified resource or timing benefit is claimed for unbuilt candidates.

A stronger placement/net-delay directive in an isolated rerun from synthesis is a
fallback physical experiment if the checkpoint-based attempt cannot help; it is
more expensive and unnecessary for establishing the present cause. The production
flow currently exposes PHYS_OPT enable, but no dedicated post-route optimization
choice; do not assume changing `FPGA_PHYS_OPT=1` would add a missing pass.

An added pipeline stage is **not recommended** for this miss. It would require
moving grant, selected slot/mask, needed-bit clearing, response alignment and drain
bookkeeping together, with potential throughput and inference-cycle effects.
Likewise, pre-registering new bank-decode state could be useful only after showing
that simpler physical/combinational options fail; it adds state/reset verification
without evidence of necessity. No false path or multicycle exception applies.

## F. Reproduction and preservation

New investigation outputs are isolated in `build/mnist-p16-timing-investigation/`.
`original-hashes.json` records the existing reports, logs, constraints and run DCPs;
`provenance.json` records settings and all project/source identities. Existing
checkpoints/reports were not regenerated or overwritten. A final SHA256 check of
all **64** files in `original-hashes.json` found **zero changes**. No full implementation,
synthesis, elaboration, simulation, training, programming or optimization was run.

The first report-only script, `E/inspect.tcl`, generated all P=16 timing reports
then stopped at an unsupported timing-object `POINTS` property query. Its log and
outputs are preserved. The corrected script, `E/inspect_retry.tcl`, queries cells
and nets directly; invocation from repository root:

```bash
bash vivado/docker/vivado-docker -mode batch \
  -source build/mnist-p16-timing-investigation/inspect_retry.tcl \
  -log build/mnist-p16-timing-investigation/retry.log \
  -journal build/mnist-p16-timing-investigation/retry.jou \
  > build/mnist-p16-timing-investigation/retry_console.log 2>&1
```

The corrected script opens the P=16 diagnostic routed checkpoint and P=8 `post_route.dcp`
sequentially, using these report commands (the retry prefixes output basenames
with `retry_` to preserve the first reports):

```tcl
set_param general.maxThreads 2
open_checkpoint $dcp
report_timing_summary -delay_type min_max -report_unconstrained -file $out/p${p}_summary.rpt
report_timing -delay_type max -max_paths 20 -nworst 20 \
    -path_type full_clock_expanded -input_pins -nets -file $out/p${p}_paths.rpt
report_timing -delay_type max -slack_lesser_than 0 -max_paths 10000 -nworst 10000 \
    -path_type summary -file $out/p${p}_failing.rpt
check_timing -verbose -file $out/p${p}_check.rpt
report_route_status -file $out/p${p}_route.rpt
```

It also saves timing-path/cell/net properties, a routed netlist export and
an effective XDC export in E, without applying new constraints to the design.
The complete script and log are the authority for executed command completion.

### Completed reproduction results

The corrected batch exited **0**, opening both retained routed checkpoints.
`retry_p16_summary.rpt` confirms −0.019/−0.019 ns, one endpoint;
`retry_p16_failing.rpt` confirms two transition paths. `retry_p8_summary.rpt`
confirms +0.182/0 ns and zero failing endpoints; its negative-path report contains
no paths. `retry_p16_route.rpt` reports all **89,680** routable nets fully routed
and zero routing errors. Detailed reports are `retry_p{16,8}_paths.rpt`; coverage
reports are `retry_p{16,8}_check.rpt`; object details are
`retry_p{16,8}_properties.txt`. Exports are `p16_routed.v` and
`p16_effective.xdc`. Vivado accepts `-nets` but emits deprecation warning 12-1569;
it can be omitted on a future invocation because net display is already default.
No warning was suppressed. The first inspection's unsupported property query was
corrected without altering the checkpoint, constraints or retained reports.

Automatic clocks are restored from the checkpoint's PLL and verified by the
fresh clock summaries; the effective XDC export also retains 20 ns primary clock
and 0.200 ns input jitter. No clock or exception was added by the inspection.
The local evidence directory is generated/ignored build material; keep it with
the original Vivado tree when sharing this report, since a Git-only document copy
does not include those large diagnostic artifacts.

## G. Post-route physical optimization experiment — 2026-10-31

**Timing closure achieved and verified by reopening the saved checkpoint.**
`phys_opt_design -directive Explore` changes final WNS/TNS from
**−0.019/−0.019 ns to +0.028/0 ns**, without additional LUTs, FFs, BRAM or DSPs.
WHS remains +0.058 ns, with no hold failures. All 89,680 routable nets are fully
routed, and unconstrained internal endpoints remain zero. Production scripts,
Scala, generated RTL, constraints, model parameters and tests were not changed.
Sections A–F above retain the original investigation and its baseline evidence;
this section records the subsequently authorized physical experiments.

### Isolation, tool support and attempts

Experiment root (abbreviated **X** below):

```text
build/mnist-p16-postroute-20261030T230423Z/
```

The directory name uses the UTC creation time (2026-10-30); the experiment was
performed on 2026-10-31 in Europe/Copenhagen. `baseline.dcp` is a byte-identical
copy of the original diagnostic routed checkpoint, whose SHA256 is recorded in
section B. `original-hashes.json` records the source checkpoint, production
sources, generated RTL, model parameters, Vivado scripts, constraints, reports,
logs and configuration. A final check found **zero changes across all 154 recorded
original files**. The existing `notes/BENCHMARK.md` edit was preserved.

Actual tool: Vivado **2026.1 build 6511674**, `xc7a200tfbv484-2`, with two threads.
`puts [help phys_opt_design]` and `puts [help route_design]` captured installed
command documentation in `X/help_capture_console.log`. This confirms:

- Post-route `phys_opt_design` is supported.
- `-routing_opt` targets routing on timing-critical nets. Selecting an individual
  optimization disables the other default physical optimizations.
- `-directive Explore` runs multiple optimization algorithms/passes. Retiming
  requires an explicit retime option/directive; neither experiment requested it.
- Post-route defaults include placement, routing, LUT restructuring and critical
  cell optimization; generic skill advice was checked against the installed tool.

Two physical attempts were made, each starting from **the original copied
baseline**, rather than applying Explore on top of the routing-only candidate:

| Attempt | Executed command | Result |
|---|---|---|
| 1 | `phys_opt_design -routing_opt` | Improved WNS by 10 ps; still fails at −0.009 ns |
| 2 | `phys_opt_design -directive Explore` | Passes at +0.028 ns; selected result |

Both logs explicitly report post-route mode. Each optimized one net, with zero
cells added or removed. Explore additionally reports **18 pin swaps**. The
logical netlist export marks `memoryB_bank_6/ram_reg_i_222__2` with
`PHYS_OPT_MODIFIED="PIN_SWAP"`. No standalone `route_design` was necessary:
post-route optimization retained complete routing, confirmed by route reports.
No synthesis, placement restart, full implementation, bitstream generation,
simulation or device programming was performed.

### Direct before/after comparison

These are fresh reports from the same baseline and candidate flow under identical
effective constraints. The saved successful checkpoint was independently reopened;
its timing, route and coverage reports reproduce the candidate result.

| Metric | Reopened baseline | Routing only | Explore, selected |
|---|---:|---:|---:|
| Setup WNS, ns | −0.019 | −0.009 | **+0.028** |
| Setup TNS, ns | −0.019 | −0.009 | **0** |
| Failing setup endpoints | 1 | 1 | **0** |
| Total setup endpoints | 86,191 | 86,191 | 86,191 |
| Hold WHS / THS, ns | +0.058 / 0 | +0.058 / 0 | **+0.058 / 0** |
| Failing hold endpoints | 0 | 0 | 0 |
| Pulse-width WPWS / TPWS, ns | +3.870 / 0 | +3.870 / 0 | +3.870 / 0 |
| Unconstrained internal endpoints | 0 | 0 | 0 |
| Fully routed / routable nets | 89,680 / 89,680 | 89,680 / 89,680 | 89,680 / 89,680 |
| Routing errors | 0 | 0 | 0 |
| Slice LUTs | 52,572 | 52,572 | 52,572 |
| Slice registers | 20,792 | 20,792 | 20,792 |
| BRAM tiles | 165 | 165 | 165 |
| DSPs | 280 | 280 | 280 |
| Worst data-path delay, ns | 9.445 | 9.436 | 9.446 |
| Worst path logic / routing, ns | 1.568 / 7.877 | 1.568 / 7.868 | 1.395 / 8.051 |
| Worst path LUT levels | 8 | 8 | 8 |

The final two delay columns refer to **different paths** after Explore; the final
9.446 ns value does not mean the original failing path got slower.

### Exact original path and new limiting path

For the exact original pair:

```text
requests_3_address_3_reg[2]/C
  → memoryB_bank_6/ram_reg/ADDRBWRADDR[4]
```

| Exact original path metric | Baseline | Selected checkpoint, reopened |
|---|---:|---:|
| Slack, ns | −0.019 | **+0.408** |
| Data delay, ns | 9.445 | 9.019 |
| Logic delay, ns | 1.568 | 1.568 |
| Routing delay, ns | 7.877 | 7.451 |
| Net `memoryB_bank_6/readHead_reg[0]`, ns | 1.432 | **1.005** |
| Logic levels | 8 | 8 |
| Clock skew / uncertainty, ns | +0.011 / 0.094 | +0.011 / 0.094 |

Names above have prefix `design_/network/executor/banked/fabric/`. The targeted
report is `X/attempt_2/original_path.rpt`. This measures approximately 426 ps less
routing delay with unchanged logic delay, clock effects and eight LUT levels.
Printed slack improvement is 427 ps because the report rounds individual values.
The pin-swap operation improved the implementation of the long selector net;
no arbitration logic or memory latency was changed. A nearby path to address pin
`[5]` now has +0.072 ns slack; it must not be confused with the original `[4]`.

The new worst setup path, in the same 100 MHz domain and clock group, is:

```text
design_/network/executor/banked/fabric/writeHead_reg[0]/C
  → write queue/address selection
  → design_/network/executor/banked/fabric/memoryA_bank_8/ram_reg/ADDRARDADDR[9]
```

It has **+0.028 ns** slack, 9.446 ns total delay, 1.395 ns logic and 8.051 ns
routing (85.232%), through eight LUT levels: LUT2×1, LUT3×2, LUT4×1, LUT5×1,
LUT6×3. Clock skew is +0.058 ns, uncertainty 0.094 ns, and the requirement remains
10 ns. Paths to the corresponding bank-B8 write-address pin have the same printed
slack. These were already near-critical passing paths in the baseline. Thus the
experiment fixes the original limiter and exposes existing write-address timing;
**28 ps is positive but still modest overall margin**, not evidence of broad
margin across future implementations or physical-board validation.

### Acceptance and functional preservation

All requested acceptance criteria pass on the preserved candidate and its reopen:
nonnegative setup with zero TNS, no hold failures, complete routing, zero
unconstrained internal endpoints, unchanged 100 MHz target and unchanged resources.
`check_timing` also retains zero no-clock, multiple-clock, generated-clock and loop
issues. External asynchronous I/O coverage is unchanged.

The logical netlist exports have identical content after removing only comments,
blank/indentation differences, the nonfunctional `DesignAttr:TELEMETRY_DATA`
attribute, and the single `PHYS_OPT_MODIFIED="PIN_SWAP"` implementation marker.
The common normalized SHA256 is:

```text
77433a63d227d1e89faa05669e11e40c8af2407570159228a5f2762e50e9b7e4
```

Ports, connectivity, LUT INITs, memory contents and sequential logic in those
exports are unchanged. The raw candidate-2 diff is retained in
`X/attempt_2_netlist.diff`; its only non-header change is the physical pin-swap
marker. This supplies direct structural evidence for preserved functional behavior;
no new functional simulation or formal equivalence run is claimed. No pipeline
register, cycle-count change, arithmetic change or protocol modification exists.

Effective XDC exports differ only in the comment containing their output pathname.
Their common normalized SHA256 is:

```text
d74eba1451dda5258434d4ebf0e9c87844a87cc9c5a55a6c61c1753764b35d83
```

Original XDC/Tcl hashes also remain unchanged. No timing exception, period, jitter,
reset constraint, placement constraint or clock relationship was changed.

Fresh DRC, methodology and CDC reports retain the baseline finding counts:

- DRC: CFGBVS-1 (1), CHECK-3 (1), DPIP-1 (47), DPOP-1 (222), DPOP-2 (164),
  REQP-1840 (20 reported; existing report-rule limit).
- Methodology: LUTAR-1 (1), SYNTH-6 (234), SYNTH-16 (32), RTGT-1 (10).
- CDC: the existing UART first-stage CDC-1 critical finding (1), and CDC-9 (1).

No warning or check was disabled, and no new finding category/count appeared.
These retained findings, including the existing report limit and asynchronous UART
warning, mean this timing result is not a claim of comprehensive board/CDC signoff.

### Preserved result and reproduction

Successful checkpoint:

```text
build/mnist-p16-postroute-20261030T230423Z/attempt_2_routed.dcp
SHA256 2227a258a9b413d1e13bddbde2ca214adb9b35c280ef65f9c922ed54289fe09e
```

The first candidate is preserved as `X/attempt_1_routed.dcp`; original and copied
baseline remain untouched. Per-stage directories `baseline/`, `attempt_1/` and
`attempt_2/` contain `timing.rpt`, `paths.rpt`, `utilization.rpt`, `route.rpt`,
`check_timing.rpt`, clocks, exceptions, clock interaction, DRC, methodology, CDC,
effective XDC, logical netlist and timing object metrics. Reopen verification adds
`attempt_2/reopened_{timing,route,check_timing}.rpt` and `original_path.rpt`.
`comparison.json` and `compare.py` retain the metric/content comparison;
`evidence-hashes.json` records hashes of the preserved experiment artifacts.
The slack-derived Fmax estimate is about 100.281 MHz (`1000/(10−0.028)`);
this is an STA estimate, not a measured hardware frequency.

Exact experiment invocation from repository root:

```bash
bash vivado/docker/vivado-docker -mode batch \
  -source build/mnist-p16-postroute-20261030T230423Z/experiment.tcl \
  -log build/mnist-p16-postroute-20261030T230423Z/experiment.log \
  -journal build/mnist-p16-postroute-20261030T230423Z/experiment.jou \
  > build/mnist-p16-postroute-20261030T230423Z/console.log 2>&1
```

The experiment opens the baseline copy, reports it, applies routing-only physical
optimization, saves/reports candidate 1, then closes/reopens the baseline because
candidate 1 still fails, applies Explore, and saves/reports candidate 2. All
commands and their completion are in the retained script and log. The final
checkpoint verification uses the same invocation with `verify_saved.tcl`,
`verify_saved.log`, `verify_saved.jou` and `verify_saved_console.log`; both main
experiment and verification exited **0**. Earlier help-output capture probes were
corrected to `puts [help ...]` before any optimization; their logs are retained.

### Recommended minimal production flow change — not implemented

The smallest integration is a guarded call in
`vivado/scripts/run_hook.tcl`, inside `run_hook::route_post`, after identity and
constraint verification and **before** `build::report route`, DRC, timing
acceptance and `post_route.dcp` export:

```tcl
if {[cfg::bool PHYS_OPT 1]} {
    phys_opt_design -directive Explore
}
```

This reuses the existing physical-optimization enable and keeps all final reports,
timing gates and checkpoint export downstream of the successful pass. It requires
no model/P hardcoding, no RTL changes and no XDC changes. If independent enable
control is desired later, add an explicit setting to the existing project content
identity rather than an unrecorded environment override. The already-hashed hook
source ensures a script change invalidates build reuse through the existing flow.

**Simply enabling the separate project post-route physical-optimization step is
insufficient with the current hook order:** the route-post timing gate rejects
this design before that later step can run. An alternative integration would
move final reporting/acceptance/export to the post-route optimization step and
enable it, but that touches more flow wiring than the in-hook call above.

The experiment tested the standalone copied routed checkpoint. Production hook
integration and its project-mode build/receipt/bitstream path have not been
executed; they require their normal flow checks when implemented. No production
script was modified, no accepted-build receipt was fabricated, and no optimized
candidate was substituted into the original failed project.
