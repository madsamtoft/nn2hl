# Stage scheduling and execution follow-up

Investigated Git revision `ec1c3233df52fb5976ab1a5e177db047a56d09c8` on `banked-activation-engines`. The current-revision baseline reproduced one RTL instrumentation error. The correction changes one status assignment. The execution FSM, memory and operators retain their original logic.

| Finding | Status and root cause | Numerical and performance impact | Disposition of existing results |
| --- | --- | --- | --- |
| Missing banked projection start | Confirmed instrumentation error. The old status event required primary configuration. A skip-only stage configures only skip. | Correct output and execution latency. Affected per-stage counters print invalid values. | Regenerate banked projection profiles used in analysis and recompute aggregates derived from them. |
| Two scalar Conv failures | Reproduced only with Treadle in the backend comparison. It has no implementation of the fixture's Verilog parameter ROMs. | Both numerical expectations are correct. Verilator passes the stall and reload cases with the original stimuli. No timing correction. | Retain native RTL results. Exclude the two Treadle runs as evidence about arithmetic or reset. |
| Independent mirrored completion | Verification gap addressed. A current or retained pulse qualifies each destination independently. | A delayed commit postpones stage completion until the second destination commits, as required. | Existing results stand. Directed skew is additional simulation evidence. |
| Drainage at transition | Correct by construction for the current stage protocols. Producing the final packet requires consuming the bounded work for the stage. Physical commit follows its acceptance. | No additional transition condition or execution cycle is needed. | Existing RTL and physical execution results stand. No new board run was made. |

## Stage events and their consumers

The scheduler selects participating destinations at `src/main/scala/generator/BankedModelExecutor.scala:192`. An ordinary stage requires primary readiness, a projection requires skip readiness, and a mirrored stage requires both. The configuration-valid signals at lines 235–245 make this an atomic launch. The FSM already uses `state === launch && launchAccepted` at line 309. This expression also defines the corrected status at line 366, including when a local stage-start register delays the pulse seen by the lanes. The scalar executor has its own launch event in `ModelExecutor.scala:184`.

On the original executor, stage 0 of the P=2 single-port projection finished at observation cycle 87 following input delivery. The monitor had seen no start. After the correction the P=2 single-port profiler reported 84 execution cycles and 16 primary reads for that projection on both complete inferences. Cycle 87 uses a different origin from the 84-cycle interval. The regression pairs each finish with exactly one start in plan order, checks A/B ownership and checks the output through stalls and restarts. See `src/test/scala/generator/BankedResidualSpec.scala:41–83`.

The baseline source has the following direct consumers.

| Consumer | Use |
| --- | --- |
| `generator/StageMeasurements.scala:15,26,46` (main) | Starts and clears delivery, parameter, stage and per-lane counters. Every finish prints, so a missing start can print reset values or stale totals from an earlier stage/inference plus finish-edge events. Each subsequent valid start resets its own interval. |
| `generator/ParallelConvSpec.scala:764`, `generator/ParallelLinearSpec.scala:169` (test) | Capture the start tick for stage duration in the respective microbenchmarks. Their single-stage Conv/Linear workloads have a primary destination. |
| `generator/ParallelExecutionSpec.scala:179,325` (test) | Checks launch ordering and identifies the launch edge for reset injection. |
| `generator/SequentialExecutionSpec.scala:50`, `model/TensorViewSpec.scala:35` (test) | Check ordered launches or count materialized stages. |

The banked inference interval starts on completed input load and ends on final stage completion (`BankedModelExecutor.scala:361–364`). `top/ModelTop.scala:34–49` counts that interval. `top/ModelTopTest.scala:95–100` records it separately from transaction cycles. On the board, `top/FPGATop.scala:55` connects it to `fpga/TensorUartBridge.scala:165–166` for serialization. The simulation summary reads the execution field and the FPGA summary reads `actual_model_execution_cycles` (`logs/sim_summarize_cycles.py:11`, `logs/fpga_summarize_cycles.py:47–58`). The stage event has no fan-out into these counters or activation data. The saved small-ResNet artifact contains projection branches (`artifacts/small_resnet_int8/model.json:310,586`), so the distinction matters when citing banked per-stage profiles for that workload.

## Historical scalar failures

The complete five-case suite passed under the project Verilator setup. An otherwise equivalent run with `SIMULATOR=treadle` passed three and reproduced both reported failures exactly. Treadle warned that the Conv weight and bias `ParameterMemoryBank` instances lacked an implementation. The native backend executes the enabled, synchronous HEX-initialized ROM (`src/main/scala/memory/ParameterMemory.scala:11–30`, `src/main/resources/ParameterMemory.v:16–23`). Both failed values equal the output zero point for a zero Conv sum. The historical invocation itself is unverified. The controlled backend change on this revision is sufficient to explain the signature.

The stage test holds an offered tap until acceptance, sends four taps per window in row-major order, checks first/end/last, stalls the final result, and checks stalled payload stability (`SequentialExecutionSpec.scala:113–167,185–240`). The first mismatch on Treadle already occurs in the unstalled run, before the abort/restart exercise. The reload case aborts at delays of 1, 17, 80 and 200 cycles, then compares two complete reloads (`SequentialExecutionSpec.scala:276–305`). The mismatch is output index 5. The delays alone do not identify a particular internal reset phase.

The fixture uses zero biases, four unit coefficients in channel 0, and four coefficients of two in channel 1. Its chain computes the signed Conv sum, clamps it at zero, applies scale one half with ties-to-even rounding, adds the output zero point of −5, and saturates to INT8. An independent run through `verification/reference/operators.py:42,51,152` and `verification/reference/onnx_reference.py:157` agreed on every output for the three patterned inputs and the reload input (4 × 18). At output index 3 of the first run the four taps sum to 86, giving 43 − 5 = 38. At reload index 5 they sum to 2, giving 1 − 5 = −4. No stimulus, traversal order, arithmetic, expected value or reset timing was changed. Related native residual and parameter-address tests passed, including stalled and restarted Conv/Linear address sequences.

## Physical completion and drainage

`BankedActivationMemory.scala:159–165` registers a completion after the final write packet retires and both local transaction counts reach zero. Write reservations span enqueue through physical lane commits and retirement (`memory/BankedWriteEngine.scala:225–246,269–285`). Read reservations span acceptance through external response consumption (`memory/BankedReadEngine.scala:320–363`). The primary owner changes on its own completed non-load fill. Skip storage has one buffer. Consequently primary-first completion can make B the source while the executor is still waiting for skip. A projection leaves the primary owner in place.

Before this investigation, the residual tests observed stage finishes and final values. `generator/StageWriteDeliverySpec.scala:23` exercised independently stalled write **acceptance**. Neither explicitly established the order of the two physical completion pulses at the executor. The executor remembers each pulse in its own register, clears both on the launch edge, and combines each current pulse with its own retained bit (`BankedModelExecutor.scala:112–121,273–292`). Clearing at launch establishes clean bits for the first execute cycle. For direct writes, a sent bit per destination suppresses an already accepted half. With registered delivery, the two-entry queue owns each packet until every selected destination accepts (`generator/StageWriteDelivery.scala:29–47`).

The new test stalls only a selected memory's final mirrored write using a test-only handshake gate. The executor, its retained bits, both memory instances, the primary swap and the completion signals are real. With no stall the two pulses coincided. With a stall the test held the packet for three further clocks after the first completion before releasing it. It sampled actual memory write handshakes, checked every enabled address exactly once per destination, checked the stage index and finish on every edge, checked both retained bits through the following launch, and consumed the residual output. See `BankedResidualSpec.scala:90–184`. The asymmetric traces establish behavior under directed backpressure. Their frequency in an unmodified workload was not measured.

The drainage implication follows from three dependencies between the producer and memory.

- **Direct stages.** Traversals stop reserving at their assigned final input, including a separate end fence for the scalar fallback. Dispatcher busy covers queued requests, response metadata and per-lane credits from reservation through operand consumption. Paired Add responses are consumed together. Each scalar core stays busy through acceptance of its final output. The packetizer marks last only when the cumulative number removed from the result FIFOs reaches the planned output size. Drain requires that count, an empty packet register, empty result FIFOs, idle cores and an idle dispatcher (`control/LaneTraversal.scala:19–56`, `generator/BankedReadDispatcher.scala:78–103,114–157`, `generator/StageScheduler.scala:39–48`, `generator/BankedStageScheduler.scala:185–241`).
- **Buffered Conv and projection.** A refill response must arrive before its row can supply the window. The producer reaches its done state after committing the final snapshot. Window drainage requires both prepared entries free, empty refill metadata and no snapshot capture/commit pending. Optional front/back replay tokens must also be empty. Every enabled channel must have accepted its taps before its final scalar result can enter the counted output packets (`control/BufferedConvControl.scala:79–109,138–190`, `generator/BufferedConvStage.scala:66–103,203–229`). Skip memory's local empty-read condition cannot itself certify an idle primary reader. The dependency from primary responses through the final projected result supplies that guarantee. The new drain probe also samples both memories' read-busy outputs.
- **Write delivery and transition.** Ordered packet delivery cannot send the last packet to all required memories while an earlier packet is pending. The executor includes delivery occupancy in `selectedDrained` and checks the predicate on the finish edge (`BankedModelExecutor.scala:253,301–315`). Optional command, RAM response and registered retirement stages remain covered by their reservations. Registered stage control checks its trailing running cycle at lines 225–233. These are control and handshake dependencies even when diagnostic assertions are disabled. The finish-edge assertion itself is unconditional Chisel code; `VERIFY=false` disables the optional verification logic and does not strip every simulator assertion. An additional FSM term would duplicate the invariant. A future operator that issues speculative reads beyond its final result would require rechecking this argument.

## Observed completion edges

Each cell gives (primary pulse, skip pulse), in clocks starting at zero on the first execute cycle of the mirrored stage. Finish occurred at the larger of the two values. Both destination address multisets were exactly the configured tensor addresses on all six runs.

| Memory / write path | No stall | Final primary write held | Final skip write held |
| --- | ---: | ---: | ---: |
| P=2, single-port, direct | (13, 13) | (19, 13) | (13, 19) |
| P=16, dual-port, pipelined delivery | (19, 19) | (27, 19) | (19, 27) |

P=16 exercises the architectural delivery queue and registered memory boundaries in simulation. The result establishes neither a physical operating point nor a natural occurrence of either skewed order. Coverage is limited to the sampled schedules and configurations. Exhaustive temporal verification over all legal stalls and pipeline selections remains open.

## Commands and outcomes

Runs used the repository root, Verilator 5.044, clang/clang++, sbt 1.12.15 and the settings in `config.mk:69–96`. The table gives the actual sbt command passed through the project's `$(SBT)` recipe. The suite name is `model.SequentialExecutionSpec` despite its generator source directory. Native suite runs used `VERIFY=true` unless specified. The two alternate-backend failures and the pre-correction projection failure are new measurements.

| Command passed to sbt or root Make | Result |
| --- | --- |
| `testOnly model.SequentialExecutionSpec model.ResidualExecutionSpec operators.ParameterAddressSpec` | 5 + 4 + 15 passed on the baseline, exit 0. |
| `testOnly model.SequentialExecutionSpec`, `SIMULATOR=treadle` | 3 passed, 2 failed, Make exit 2. Both historical mismatches reproduced. |
| `testOnly model.BankedResidualSpec -- -z "projection Skip without swapping A/B at P=2 dual=false"`, original RTL with event monitor | 0 passed, 1 failed, Make exit 2. Missing start on the first projection. |
| `testOnly model.BankedResidualSpec -- -z "retain mirrored completion"` | 2 passed, exit 0. Three completion orders per case. An initial version of the monitor missed the transfer when it released the stall **after** sampling the edge (2 failed, Make exit 2). Moving the stimulus before the sample fixed the scoreboard. |
| `testOnly model.BankedResidualSpec -- -z "read packed primary"` | 4 passed, exit 0. P=2/4, single/dual-port, pipelining off. Mirrored, ordinary and paired-read stages. |
| `testOnly model.BankedResidualSpec -- -z "commit projection"`, `JDK_JAVA_OPTIONS=-Dnn2hl.profile=true` | 4 passed, exit 0. P=2/4, both ports, pipelining off, two complete inferences per case after an aborted load/run. |
| Same projection selector, `PIPELINING=1 VERIFY=false` | 4 passed, exit 0, with optional verification logic disabled. |
| `testOnly model.ParallelConvSpec -- -z "pipeline snapshot reads" -z "drain architectural delivery"` | 2 passed, exit 0. Snapshot response/commit and reset, plus a P=16 pipelined dual-port complete executor with grouped Conv controls. |
| `make test-model MODEL=housing_mlp PARALLELISM=P TEST_VECTORS=2` for P=1, 2, 4 | 1 test and 2 verified inferences per P, exit 0 for each. Both vectors measured 1680, 891 and 483 execution cycles respectively, matching the corresponding non-pipelined single-port rows in `logs/sim_cycles.md:181` and `logs/fpga_cycles.md:181`. |
| `compile` | Passed, exit 0. |
| `PYTHONPATH=. .venv/bin/python -B /tmp/nn2hl-stage.dQDHR3/reference.py` | Compared the four scalar fixture inputs against the repository's Conv, ReLU and Requantize integer reference functions, 72/72 output comparisons passed, exit 0. |

For the suite selectors the invocation was `make -f /tmp/nn2hl-stage.dQDHR3/check.mk check SUITES=... FILTER=...` with the Make settings above. The temporary target includes `config.mk` and executes `$(SBT) "testOnly $(SUITES) $(FILTER)"`; inner quotes of multiword ScalaTest filters are escaped in `FILTER`. The first sandboxed launch encountered a read-only sbt boot lock and executed zero tests. The reported counts come from the subsequent runs with cache access. The Python check read the fixture HEX and JSON in place. All saved-model comparisons used the existing integer manifest and vectors.

**Regeneration decision.** Retain whole-model RTL results, numerical comparisons, board execution-cycle measurements and the physical results recorded for the evaluated builds. Re-run only affected banked per-stage profiling simulations if those measurements are used, including summaries calculated from their projection rows. The scoped correction supplies start events for those runs. Physical timing, resources and board behavior were not remeasured in this investigation. The original historical test command and any external profiling datasets remain unverified.

## Section 2.11 – Testing

```latex
Directed RTL simulations checked the banked executor at the physical
completion of each destination tensor. A mirrored stage retained the first
memory-completion pulse and advanced on the cycle in which both destinations
had completed. With the final write stalled independently at either memory,
the tests observed primary-first, skip-first and simultaneous completion.
Each destination accepted every output address exactly once. The primary
buffer changed ownership on its own commit, and a skip-only projection
preserved the primary source for the following stage.

At stage completion, the tests checked that the selected scheduler had
drained its operand and result paths and any registered write delivery.
For projections they also checked that the primary activation memory had
no outstanding read reservation. The final projected result depends on the
return of the primary operands and on acceptance of the resulting write
by skip memory. This ordering makes drainage an invariant checked at the
transition without requiring an additional scheduling cycle.
```
