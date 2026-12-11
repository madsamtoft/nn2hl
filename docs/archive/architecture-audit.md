# Architecture audit and conservative cleanup — 2026-10-17–18

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

## Baseline and scope

The baseline is commit `c38794d98f9e651cc0e38df8aa1ee67001e73b51` **plus the starting working-tree changes**, not HEAD alone. Twelve tracked files were already modified; the clock-generator Verilog/Scala, ShengtengProTop, clock Tcl, board simulation and `fpga-clocking.md` were already untracked. Those changes belong to the user. Initial status, patch and SHA256 source inventory were saved under `/tmp/nn2hl-audit/` before editing. No training, programming, arithmetic, clock constraints or scheduling changes are part of this cleanup.

The [inventory](../architecture.md) lists all production Scala, test sources, Python, Make targets, RTL resources, Tcl and board constraints present at the start. Ignored generated outputs are excluded from the source inventory. No tracked HEX, FIRRTL, class files, checkpoints, bitstreams, ONNX, reports or build-directory outputs were found.

## Active architecture

Training/export lives in `training/`; extraction lives in `extract/`, with `training.extract` and `training.inspect_onnx` retained as public compatibility entry points. Integer references and provenance checks live in `verification/`. `ModelLoader` resolves extracted models and parameters. `SchedulingPlan` and `NodeSemantics` determine stage composition, tensor views, storage widths, physical layouts and traversal at elaboration time.

`ModelTop` instantiates `ModelExecutor`. P=1 uses two `TensorMemory` instances owned by `MemoryHandler`, one shared configurable `WindowControl`, separate pool/sequential traversals and one `StageScheduler` per planned stage. The handler changes ownership on final accepted output writes. P=2/P=4 select `BankedModelExecutor`, `BankedStageScheduler`, `BankedReadDispatcher`, partitioned `ActivationBank` memories and scalar operator lanes. Banked completion waits for physical write commits and outstanding reads as well as scalar drain. These are distinct, active implementations.

`NodeBuilder` constructs scalar Conv, Linear, MaxPool, ReLU, Requantize, Tanh and Softmax paths. Conv/Linear use external parameter-response contracts; the stored adapters own P=1 ROM addressing, `LaneLinear` owns neuron partitions and `ConvParameterDelivery` owns channel partitions/arbitration/broadcast. Flatten/Reshape normally change descriptors only; stored compaction and standalone operator implementations remain available. Views, chaining-off mode and the scalar Softmax fallback remain supported.

`FPGATop` owns the asynchronous-assert/two-flop-release reset boundary, ModelTop and the UART bridge. `ShengtengProTop` wraps it with the existing Clocking Wizard resource and board reset polarity. Tcl generates the PLL/MMCM IP. The Shengteng profile is 50 MHz input, 100 MHz output, Artix-7 `xc7a200tfbv484-2`; legacy direct-clock generation and the independent 50 MHz `UartHeartpacketTop` remain separate entry points. `ParameterMemory.v` remains active. Existing P=8/P=16 evidence/tests are retained without extending those configurations.

## Initial findings and disposition

This table was written before implementation. “Low” means no active production hardware behavior changes; removals of unused Scala types still remove their source API. Repository caller searches and compiled discovery establish repository use, not use by unknown external projects. No assertion counter, live signal, state, queue or hardware port is approved for removal by a synthesis warning alone.

| Subsystem / affected files | Classification and evidence | Benefit | Verification / risk |
| --- | --- | --- | --- |
| `memory/DualPortRAM.scala`, `memory/RamTdpWf.scala`, `resources/RamTdpWf.v` | **Remove.** No caller of DualPortRAM; it is the sole caller/resource owner of RamTdpWf. Current storage instantiates SyncReadMem directly in TensorMemory/ActivationBank. Both legacy backends are unreachable from production and tests. | Remove an unused two-backend RAM stack. | Compile all sources; compare emitted production RTL and BlackBox lists. Low; removes unused API only. |
| `memory/TensorReader.scala`, `interfaces/Interfaces.scala: MemoryOperatorIO` | **Remove.** No instantiation in source or tests. MemoryOperatorIO is used only by this legacy reader. Production drains use SequentialTraversal plus MemoryHandler or the banked gather. History shows the reader arrived with the earlier ping-pong refactor; there is no retained regression suite for it. | Remove an unused read/capture/emit controller and its private interface. | Full test compilation and RTL comparison; retain TensorReadPort, which has active consumers. Low; unused API removal. |
| `generator/HardwareTensor.scala: MemoryTensor` | **Remove.** Legacy descriptor with no construction or match; NodeBuilder consumes StreamTensor or TraversalTensor. | Remove an obsolete alternative and import. | Compile and planner/node/model tests. Low. |
| `control/WindowTraversal.scala` | **Remove.** Tracked zero-byte source, no declarations. Actual WindowTraversalBounds is in WindowControl.scala. | Remove misleading source-map entry. | Compile; fix architecture source map. Low. |
| `stream/TensorStream.scala: LaneAddress/laneAddress/finalPacket` | **Keep.** Softmax consumes laneAddress and finalPacket independently of TensorReader. counterWidth and connectCombinational also remain active. | Preserve grouped reductions and final probability masks. | SoftmaxTest, full source compilation. High risk if removed based only on the reader caller. |
| `operators/common/QuantizedMath.scala: roundFixedSigned` | **Remove.** No callers, including wildcard-import consumers. Requantize implements its active rounding across its arithmetic registers; it does not call this combinational helper. | Remove a dead alternate rounding implementation without touching active arithmetic. | Compile, Requantize/Softmax tests and production RTL comparison. Low. |
| `operators/MemoryHarness.scala`, `testutil/HandlerHarness.scala` | **Consolidate.** Duplicate HandlerHarness and OperatorStorage implementations have identical executable Scala tokens; operator wrappers can import the existing testutil implementation, as NodeTop already does. | One source for real-memory test wiring; keep all suites and assertions. | Compile tests; ConvSerial, Linear, MaxPool, Softmax, WindowControl and node references; compare test results. Low, test-only wiring. |
| `testutil/TestUtils.scala: projectedCycles/formatCycleCount` | **Remove.** No callers; model suites report measured cycles directly. Comment incorrectly implies only P=1 is simulated. | Remove unused projection/reporting helpers. | Test compilation and cycle-log comparison. Low. |
| `docs/architecture.md` | **Simplify.** Correct the empty WindowTraversal entry and record active banked traversal/parameter ownership. | Source map matches actual implementation. | Source review. Low, documentation only. |
| `MemoryHandler`, `TensorMemory` | **Keep.** Length/configuration, addressed writes, pending/held response state and source selection have distinct contracts. Some length metadata exists only with verification enabled. | Preserve one-cycle responses, final-write ownership and stalls. | MemoryHandlerSpec, TensorMemoryTest, controller and integration suites. High risk if changed. |
| `SequentialTraversal`, `PoolControl`, `WindowControl`, `ConvLaneTraversal`, `LaneTraversal`, `ReadLayout` | **Keep.** Registered physical addresses, grouped/three-pass Softmax, spaced views and lane-local windows have distinct consumers. Dynamic ReadLayout is exercised by test harnesses; static production layout does not make it globally obsolete. | Preserve address order, padding, singleton/odd geometry and compaction fallback. | Controller, view and banked lane suites. High risk if changed. |
| `operators/Conv.scala: tapIndex`; `operators/Linear.scala: inFeature` | **Keep.** Vivado removes tapIndex because its consumers are assertions. inFeature checks boundaries and supplies StoredLinear addressing for power-of-two feature counts or one output; optimization is configuration-dependent. | Preserve verification and conditional parameter-address behavior. | ParameterAddressSpec, scalar core tests, P=1/2/4 numerics. High risk if removed blindly. |
| `Conv` response-hold registers; `Linear` accumulate/drain/wait states; `Requantize` elastic/arithmetic stages | **Keep.** Responses arrive one cycle after acceptance, must survive stalls, and carry aligned metadata. MAC commit and output exposure occupy different clocks. | Preserve exact rounding, latency and backpressure. | Operator protocol/parameter tests and numerical references. High risk if changed. |
| `BankedActivationMemory`, dispatcher credits/metadata/operand queues, stage result/packet queues, output gather | **Keep.** Reservation, delivery, enqueue and physical commit are separate events. Empty partition storage may synthesize away in one geometry. | Preserve independent stalled lanes, conflict handling, restart and final barrier. | Banked memory/dispatcher and parallel model suites. High risk if changed. |
| `ParameterFeeders`, Linear/Conv parameter banks, `ParameterMemory.v` | **Keep.** Stored adapters are used by P=1, scalar lanes use partitioned ROM delivery; matching data widths do not make the owners interchangeable. | Preserve ROM contents, enabled addresses and one-cycle alignment. | ParameterAddressSpec, StoredConvSpec, parallel Conv/Linear and model references. High risk if changed. |
| `LaneWork`, `LaneOutput`, `LaneOutstanding`, `LaneCompletion` | **Keep.** LaneWork drives production assignments; the reference snapshots are explicitly tested in SchedulingPlanSpec. They do not instantiate hardware. | Preserve useful executable completion/identity contracts. | SchedulingPlanSpec. Low maintenance cost. |
| `BankedScalarReadAdapter` | **Keep.** Optional bridge with dedicated banked-memory tests and documented latency; absent from production by design. | Preserve independently tested protocol compatibility. | BankedActivationMemorySpec. Medium risk if removed. |
| Flatten/Reshape implementations, stored path switches, tensor-view compaction | **Keep.** Used by standalone tests, chaining/view comparisons and incompatible physical layouts. | Preserve fallback and coverage. | View, shape, planner and model suites. High risk if changed. |
| UART packer/serializer/bridge, native heartpacket, host capture/listen/ROM audit/simulation scripts | **Keep.** Distinct serial framing, tensor packing, repeat/fault/reset, passive diagnostics and parameter investigation duties. Diagnostic evidence is not dead code. | Preserve UART and physical debug workflow. | Uart50MHzSpec, UartHeartpacketSpec, Python diagnostics, saved-vector serial replay. High risk if changed. |
| ShengtengProTop, ClockGenerator, clock_ip/clock_sim/async_io Tcl, both XDC profiles | **Keep.** Existing user changes and actively used clock/reset/board workflows. PLL/MMCM share a deliberate stable wrapper. Legacy and board profiles are separate configurations. | Preserve board pins, IP, synchronizers and 50→100 MHz clock. | Vendor clock simulation and P=1 board synthesis/route. High risk if changed. |
| Scala tests and fixtures generally | **Keep.** 44 discovered suites exactly match the reviewed inventory (41 unit/integration, three model-dependent). Helpers are intentionally compiled without discovery. Related Conv tests cover different numerical, throughput, stall and parameter contracts. | Preserve meaningful coverage, including existing higher-P regressions. | Compare discovered sets and nonempty JUnit reports. No suite deletion proposed. |
| Python training/export/extraction/reference entry points, Make subsystem ownership | **Keep.** Make, tests and compatibility modules consume them. Extraction supports more graph forms than hardware; this is documented, not proof its handlers are dead. | Preserve export manifests, deterministic reference comparison and public CLIs. | Existing 95 Python tests and saved models. Medium/high risk if changed. |
| root `config.mk: PART`, `control.Window.parallelism`, `Sequential.groups` | **Investigate further.** Root PART has no workflow consumer (FPGA_PART is active); Window.parallelism is reserved/validated but does not drive WindowControl. Removing constructor/configuration knobs changes public source/configuration interfaces. | Potentially reduce misleading configuration. | Review compatibility, change docs/callers and elaborate configurations before approval. No implementation in this pass. |
| root `Makefile: all`, model metadata loads, repeated stage plan construction | **Investigate further.** all can train twice/overlap under -j (already documented/tested); deduplicating loads/plans or changing workflow ordering can alter behavior. | Possible host-time savings. | Separate reviewed behavior change and focused workflow/planner tests. Approval required. |
| `top/ModelTop.scala`, `top/FPGATop.scala` App model-name fallback | **Investigate further.** The Apps consult `A_Other/model`, while test/Make configuration uses `model`. Make passes the model argument explicitly, so its active elaboration path is unaffected. | Potentially correct a stale direct-CLI property fallback. | Confirm intended CLI compatibility and approve before changing which model is selected. Medium behavioral risk. |
| `AGENTS.md`, `src/test/AGENTS.md`, `vivado/AGENTS.md` guidance referring to P=1 only / older part | **Simplify**, following verification of the actual paths. Current architecture, strict P=1/2/4 model tests and the board build establish banked execution and the -2 Shengteng default. Update prose only. | Avoid stale guidance in future work. | Source, test and build evidence; no runtime configuration change. Low. |

## Baseline verification and physical evidence

Scala `compile`, `Test/compile` and `ciDiscover` passed with sbt 1.12.15, Scala 2.13.14, Java 17.0.18, Chisel 3.6.1 and ChiselTest 0.6.2. The first sandboxed launch could not acquire `~/.sbt/boot/sbt.boot.lock`; running with cache access succeeded. Discovery matches all 44 inventory entries.

`python3 -B -m ci.run_python` discovered 12 modules and ran 95 cases: **93 passed, two failed**. Both failures are in `tests/test_makefile.py` (`test_parallel_preparation_waits_for_training_and_forwards_settings`, `test_standalone_training_and_cli_forwarding`), whose expected argv omits the existing training `--device cpu`. These failures were recorded before edits; neither tests nor training commands are changed to hide them.

Existing integer references for simple_mnist/mnist have legacy manifests; ci_chain has a schema-v2 manifest and two canonical vectors. Strict provenance remains enabled. No legacy override, tolerance or expectation change is part of this cleanup.

The monolithic standalone Scala invocation aborted before edits with native `pthread_create failed`, followed by sbt's lost-client warning, during ReshapeTest after hundreds of completed cases. Its parent sbt process stalled and was terminated (exit 143). This is a baseline infrastructure failure, not a failed numerical assertion or a cleanup regression. Completed current-run JUnit reports were retained; remaining suites are run in separate JVM batches. The failure is not fixed or suppressed in source, and successful focused runs do not establish that the monolithic invocation is reliable. The exact cause of thread exhaustion remains unproven.

Strict ci_chain model/node tests passed at P=1/2/4 (14 cases per configuration: 11 expanded nodes, one loader and two complete-model tests). Both canonical vectors were consumed, including deterministic stall/reset schedules. Native test JVMs use the compiled sbt test classpath and unchanged suites; compiler-cache permission failures from initial restricted launches were separately retained and resolved by allowing normal cache access. The UART diagnostic additionally passed two repeated simple_mnist transactions against the original explicit HEX files, checking ROM initialization, accepted tensors, final markers and serial bytes. That transport comparison does not attest the legacy reference corpus.

The pre-existing clocked simple_mnist P=1 routed reports were copied before any new build. They describe Vivado **2026.1 build 6511674**, `xc7a200tfbv484-2`, ShengtengProTop, PLL 50→100 MHz. These are historical working-tree measurements until a fresh baseline elaboration/build establishes source identity.

| Metric | Existing synthesis | Existing routed |
| --- | ---: | ---: |
| LUTs | 636 | 599 |
| FFs | 533 | 542 |
| BRAM tiles (20 RAMB36 + 3 RAMB18) | 21.5 | 21.5 |
| DSPs | 8 | 8 |
| PLL / MMCM / BUFG | 1 / 0 / 2 | 1 / 0 / 2 |
| Worst setup slack | See retained report | +2.460 ns |
| Worst hold slack | See retained report | +0.084 ns |
| Worst pulse-width slack | See retained report | +4.500 ns |

All 1,626 routable nets were routed, with zero routing errors. Existing CDC-1 on UART RX, reset-combination LUTAR-1 and CFGBVS/CONFIG_VOLTAGE findings remain as documented in [clocking validation](../fpga.md). These do not authorize source deletion or establish physical-board correctness. Synthesis also removes an inferred RAM read-enable pipeline register and an assertion-only laneValid input; those are lowering/verification details, not obsolete stream contracts.

## Implemented cleanup groups

1. **Test-only consolidation:** operator wrappers import the existing `testutil.OperatorStorage`; their duplicate OperatorStorage and HandlerHarness definitions were removed. The two copies contained 1,206 identical executable tokens before editing. Removed the unused WindowControlSpec import and unused `projectedCycles`/`formatCycleCount` helpers. Test compilation and all 38 focused cases passed across ConvSerialSpec, LinearTest, MaxPoolTest, SoftmaxTest, WindowControlSpec and ModelReferenceTest. No assertions, expectations, seeds, suite inventory or fixtures changed.
2. **Unused production source:** deleted DualPortRAM.scala, RamTdpWf.scala, RamTdpWf.v, TensorReader.scala and the empty WindowTraversal.scala. Removed MemoryTensor, MemoryOperatorIO and unused roundFixedSigned. The deleted reader's state/index/saved registers and the deleted Verilog RAM's storage/output registers existed only in unreachable modules; no live design register, signal or port was removed. Retained TensorReadPort and all TensorStream helpers because other modules consume them. Production/test compilation and discovery passed; obsolete class products are absent from the compiled output.
3. **Documentation:** corrected the architecture source map, BankedActivationMemory's ownership comment, P=1-only agent guidance and the old part suffix. The existing user clock-layer changes are preserved; only the source-map row was changed in the already-modified architecture document. No Make recipe, Tcl flow, board profile, clock/reset, arithmetic or protocol implementation was altered.

Production/test source is **284 net lines smaller**, with five files removed and no replacement abstraction or framework. The dated inventory deliberately records the pre-cleanup files. Historical diagnostic documents, ignored evidence, model artifacts and reference vectors remain intact.

## Validation and comparisons

The complete baseline coverage comprises **41 standalone suites / 351 passing cases**, assembled from complete current-run reports plus focused invocations of the suites remaining after the monolithic abort. All 44 compiled suite names still match the unchanged CI inventory. Final standalone-suite reruns are performed in batches of at most six suites per JVM, using the compiled sbt test classpath, existing tests and normal Verilator 5.044 settings. This execution choice is recorded separately from the unfixed monolithic failure; it does not change project test infrastructure.

The fresh baseline P=1 elaboration was byte-for-byte identical to the pre-existing board RTL, establishing source identity for the isolated baseline build. Post-cleanup simple_mnist board elaboration passed at P=1/2/4. At each P, **the full emitted SystemVerilog is identical after stripping comments and whitespace**. Both active Verilog resources, ParameterMemory and FpgaClockGenerator, are byte-for-byte identical. Resource-list basenames and the 100,000,000 Hz UART clock metadata match. FIRRTL/source-location annotations and output-directory paths are not asserted byte-identical. This is emitted-RTL structural evidence and simulation, not formal equivalence.

| Elaborated instances for simple_mnist | P=1 | P=2 | P=4 |
| --- | ---: | ---: | ---: |
| TensorMemory | 2 | 0 | 0 |
| ActivationBank | 0 | 4 | 8 |
| Conv / Linear / MAC | 1 / 1 / 2 | 2 / 2 / 4 | 4 / 4 / 8 |
| ParameterMemory | 4 | 8 | 16 |
| FpgaClockGenerator | 1 | 1 | 1 |

These counts follow instantiated hierarchy recursively, including shared module definitions; they are not counts of unique RTL definitions or claims about physical primitives. Other models select MaxPool, Softmax and fallback paths as covered by the standalone and ci_chain suites.

The post-cleanup Python run again reports **93 passes and the same two failures out of 95**. No new compiler warnings appeared in the affected compilation groups. The post-cleanup simple_mnist UART replay passes and matches all 45 baseline ROM/model-output/UART/pass transcript records, including accepted-output and serial cycle positions. Its ten-byte result remains `80 80 B0 80 88 8F 8E 8A 80 80`, repeated twice. Physical UART communication was not attempted.

| Strict ci_chain model, two vectors | Baseline cycles | Post-cleanup cycles |
| --- | ---: | ---: |
| P=1 | 250 / 249 | 250 / 249 |
| P=2 | 244 / 245 | 244 / 245 |
| P=4 | 221 / 222 | 221 / 222 |

Cycles include the existing setup/load/drain boundary; protocol stress clocks remain excluded. Both expected output vectors are exactly `[25, 40, 63]`. The model includes Conv/ReLU/requantization, pooling, views, explicit format conversion, Linear, Tanh and the scalar Softmax fallback. Node tests compare all 11 expanded nodes against both vectors.

All **351 standalone cases across 41 suites passed after cleanup**, with complete, nonempty JUnit reports and no failed/skipped cases. All **42 strict model/node/loader cases** also passed across P=1/2/4. All 24 node/model cycle measurements at each P match the baseline, not just the complete-model rows above. The final emitted suite inventory remains unchanged at 44 suites. This establishes the exercised numerical/protocol coverage; the original monolithic JVM abort remains an explicit baseline limitation.

Both isolated P=1 board builds passed synthesis, routing, timing gates and bitstream generation without programming hardware. Matching source/model data, default precision, 50→100 MHz PLL, target part, constraints, six-thread flow and physical optimization were used. Results are **identical**, so this cleanup claims a source-maintenance benefit and no physical-hardware reduction or timing improvement.

| Metric | Baseline synthesis | Candidate synthesis | Baseline routed | Candidate routed |
| --- | ---: | ---: | ---: | ---: |
| LUTs | 636 | 636 | 599 | 599 |
| FFs | 533 | 533 | 542 | 542 |
| BRAM tiles | 21.5 | 21.5 | 21.5 | 21.5 |
| DSPs | 8 | 8 | 8 | 8 |
| PLL / MMCM / BUFG | 1 / 0 / 2 | 1 / 0 / 2 | 1 / 0 / 2 | 1 / 0 / 2 |
| Worst setup slack | +3.194 ns | +3.194 ns | +2.460 ns | +2.460 ns |
| Worst hold slack | +0.059 ns | +0.059 ns | +0.084 ns | +0.084 ns |
| Worst pulse-width slack | +4.500 ns | +4.500 ns | +4.500 ns | +4.500 ns |

Actual build-warning identifiers/counts match: Synth 8-2898 ×25 (ignored assertions), 8-6014 ×3 (unused sequential elements), 8-7129 ×1 (unloaded verification input), 8-6430 ×3 (RAM collision advisories). Both DRC reports retain the same CFGBVS-1 and DSP pipeline advisories. Fresh checkpoint diagnostics also match: all 1,626 routable nets are fully routed, zero routing errors, zero unconstrained internal endpoints, and identical pulse-width reports. Methodology retains LUTAR-1 ×1, SYNTH-6 ×15 and SYNTH-16 ×4. Both fresh CDC summaries retain the same **Critical input-port crossing** (two endpoints, one safe and one unknown). The earlier detailed report identifies the UART RX finding described above; no clean CDC signoff is claimed.

The existing vendor testbench passed on candidate RTL and real Clocking Wizard PLL simulation: lock/relock, 100 MHz output period, asynchronous reset assertion, two-generated-edge release, injected lock loss and UART idle. The success marker is `candidate/clock-sim/clock_sim.pass`; the existing MMCM evidence and configuration are retained, but MMCM was not rerun in this pass. Neither analysis nor simulation changed implementation options, waived findings or programmed hardware.

## Limits and remaining decisions

- The original simple_mnist and mnist corpora fail strict provenance preflight because their manifests lack schema_version, test_indices and vector_sha256. They are left unchanged; neither legacy opt-in nor fresh reference generation was silently substituted. Full strict before/after coverage uses the existing schema-v2 ci_chain corpus at P=1/2/4. The explicit-file UART replay is supplementary evidence with the narrower scope described above.
- The native thread-creation failure in the monolithic standalone invocation and the two Python training-argv expectation failures predate cleanup and remain unresolved. Smaller successful invocations establish coverage, not a fix to the original command.
- Remove/rename reserved Window.parallelism or unused root PART only in a separately reviewed public-configuration/API change. Changing `make all` ordering/repeated training, caching model loads/plans, shrinking live counters/queues or replacing memory/traversal owners requires behavior-specific evidence and approval before implementation.
- Existing CDC/reset/board-voltage findings remain separate from numerical/timing success. No warning was waived, no physical board was programmed, no precision/rounding was changed and no P=8/P=16 development was undertaken.

Detailed logs, initial patch/hashes, per-suite JUnit reports, RTL comparison hashes and the initial audit are retained under the ignored `vivado/build/architecture_audit/evidence/` directory. Baseline/candidate board projects, reports, checkpoints and bitstreams use separate sibling directories; generated RTL uses `generated/architecture-audit/{baseline,candidate}-p{1,2,4}/`. Raw UART simulations use `build/architecture_audit/{baseline,candidate}-uart/`.
