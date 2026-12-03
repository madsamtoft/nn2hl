# Automatic pipelining V9: registered Requantize output

This is one pipeline experiment; software verification results and any
remaining blockers are recorded below. No V9 Vivado synthesis, implementation, physical
optimization, or bitstream generation is authorized or performed. Routed
100 MHz closure remains unverified. The supplied running V8 Phase 2.3 values
are intermediate estimates, including its negative hold slack; they do not
establish final setup or hold failure.

## Hypothesis and selection

The historical V7 worst path runs from a Linear Requantize `roundUpReg` into
its addressed two-entry result queue: 9.183 ns data delay, seven CARRY4s,
2.623 ns logic and 6.560 ns routing, with maximum listed fanout eight. V8
already separates physical RAM return from logical response reconstruction.
The one new V9 boundary targets the independently supported Requantize result
path. See [the retained source/path mapping](automatic-memory-pipelining-v8.md#available-path-evidence-and-source-mapping).

`MemoryPipelining.resultPlan` selects a local elastic output register when
pipelining is enabled, more than one scalar chain exists, and actual active
chains times Requantize output width exceeds 128 bits. This deterministic
structural budget estimates distributed output wiring, not physical timing.
It uses neither a requested-P equality nor a model name. For example, eight
32-bit outputs select the same cut, while sixteen 8-bit outputs do not. Pruned
lanes and scalar fallback use their actual instantiated geometry. Both scalar
and dual-port activation layouts use the same execution selection.

The register is immediately after every selected Requantize, including when
Requantize heads a stage or precedes a fused element-wise tail. Rounding,
zero-point addition, and saturation remain the existing operator's arithmetic.
The resulting path is arithmetic register -> rounding/saturation -> local
output register, then output register -> fused tail -> addressed result queue.
It separates the queue destination from arithmetic, without claiming to split
the arithmetic carry chain itself. No second pipeline hypothesis or unrelated
combinational optimization is included.

## Transaction and completion contract

The new one-entry elastic stage captures the complete `TensorPacket`: data,
`laneValid`, and `last`, with a single validity register. There is no forward
bypass. Empty or draining state accepts one new packet; full stalled state holds
all payload bits and validity. Simultaneous drain/refill retains one packet per
cycle. The boundary adds one unstalled cycle per selected node and one packet of
storage per selected scalar chain. It does not add a fixed-cycle scheduler delay.

The register lives inside `StageScheduler`'s existing inactive/reset scope.
Reset/inactivation cancels validity and gates acceptance/delivery. Completion
still uses the final accepted external stage output; a held final registered
packet keeps the core busy. Both banked parents still assign addresses and advance
positions only on that same accepted core output. Their drained conditions and
the executor's physical memory-commit barrier are unchanged. The existing memory
banking, port mapping, response capture, arbitration, reservations, duplicate
handling, Conv cache/snapshot ownership, and all active assertions remain.

`PIPELINING=0` does not elaborate the new registers. Pipeline strategy version 9
retains existing memory and stage-control selection and adds `result_delivery`
metadata: stage and stream-node index, actual scalar instances, data width,
estimated aggregate output bits, selected `requantize-output` boundaries, and
per-node/per-stage additional latency. Memory `depth` and read/write latency
fields still describe the memory fabric, independently of execution latency.

For the saved MNIST P32 graph, Conv1, Conv2, Pool2/Flatten/Requantize, and
Linear1 each select 32 local 8-bit registers. Their Requantize-to-queue delivery
gains one cycle each.
The ten-chain Linear2 and scalar Softmax fallback do not select a new boundary.
P16 scalar and dual layouts retain their current execution pipelines. No public
configuration option was added.

## Software verification and cycles

Evidence is isolated under `build/automatic-pipelining-v9-20261109/`. The
preflight preserves the starting staged/unstaged diff, source copy, status,
and source/model/reference/constraint hashes. Starting production sources match
the retained V8 stage-control source identity exactly. A fresh baseline strict
P32 dual simulation passes at 154434 inference / 154474 transaction cycles,
matching that retained implementation. References are not regenerated.

The broad Scala command executes 260 tests. Its only three failures are the
P2/P4/P8 channel-address tests, which initially cannot load the absent
`src/test/resources/models/channel_address_int8/model.json`. The existing
`ci.generate_models.fixtures` function provisions deterministic CI fixtures in
an isolated workspace; only missing fixture files are copied into test resources.
No saved MNIST data or reference is replaced. All three targeted reruns pass.
Original logs and failed XML reports remain intact. Exact test-name matching
confirms their resolution, rather than dropping or weakening the cases.

All 267 unique Scala regression cases pass after resolving that precondition:
memory protocols (96), pipeline selection/structure (4), dispatcher (10),
execution (35 plus two new fused-chain cases), Linear (34), Conv (63), parameter
addressing (15), TensorMemory (3), and scalar sequential chains (5). Both new
P32 fused-chain cases pass with two selected cuts in one stage, scalar/dual-port
banks, backpressure, partial packets, changed inputs and repeated runs.
They explicitly enable the executor while the global property is off, checking
constructor propagation. `make test-operators` also passes all 95 tests in
14 suites, including all 27 Requantize cases. Production Scala compilation passes.
These successful commands exit 0. The initial missing-fixture regression exits 1.

All nine strict saved-reference model configurations pass (one unchanged trusted
integer vector per configuration, verification assertions enabled, legacy mode
off, Requantize precision 32 / Softmax 24):

| P | Dual port | Pipelining | Inference cycles | Transaction cycles |
| --- | --- | --- | ---: | ---: |
| 1 | false | 1 | 4701000 | 4701797 |
| 2 | false | 1 | 2351700 | 2352108 |
| 4 | false | 1 | 1174308 | 1174517 |
| 16 | false | 0 | 305161 | 305219 |
| 16 | false | 1 | 306946 | 307009 |
| 16 | true | 0 | 294210 | 294268 |
| 16 | true | 1 | 295326 | 295388 |
| 32 | true | 0 | 153153 | 153187 |
| 32 | true | 1 | 154438 | 154478 |

P32 enabled increases by **4 inference cycles (+0.002590103%)** against the
fresh current-V8 baseline, 154434 -> 154438. Transaction cycles also increase by
four, 154474 -> 154478. Conv1, Conv2, Pool2/Requantize, and Linear1 each add one
cycle; the other three stages are unchanged. All stage physical read/write,
read-stall, write-stall and conflict counts match that baseline. P16 scalar and
dual enabled counts are unchanged from the retained V8 implementation (+0 / 0%).
P1/P2/P4 and P32 disabled counts also match their retained results. These are
tensor-level simulations, not UART or physical-board inference, and one vector
does not establish exhaustive numerical equivalence.

All eight isolated board elaborations pass, and their metadata validates as
version 9. Emitted P32 hierarchy contains 128 local output registers / 1408 bits,
matching metadata. Every selected module captures the Requantize output into
that register and drives its stage output from the register, with no forward
bypass. The six existing memory boundaries remain selected (four extra read
cycles, two extra write cycles), along with the existing one-cycle stage-control
boundary. The new execution latency is separate from those memory latency fields.
All seven other emitted configurations contain zero new result registers.

Full active RTL and initialization hashes compare equal to frozen V8 for enabled
P16 scalar/dual, and disabled P1/P4 scalar and P32 dual. Normalization removes
only Scala source-location comments and diagnostic line numbers; assertion
conditions and messages remain compared. P32's `BankedActivationMemory` module
is also unchanged. The final integrity check confirms 49 protected arithmetic,
memory, model/reference, constraint and clocking files unchanged. No old Vivado
RTL/project/report directories are regenerated. Detailed machine-readable results
are `scala-regression-results.json`, `operator-results.json`, `model-results.json`,
`rtl-equivalence.json`, `rtl-inspection.json`, `result-connectivity.json` and
`protected-integrity.json` under the evidence root.

The native simulator uses the existing sbt/Verilator/Clang setup. A first
sandboxed sbt invocation exits 1 because its external boot lock is read-only;
the successful invocation uses normal installed-cache access. An initial
standalone inspection-script import failure (exit 1) is retained; setting
`PYTHONPATH` to the repository root fixes it, and final inspection exits 0.
No dependency is installed. The runner contains software tests and isolated
Chisel elaboration only; it does not execute the FPGA build command below.

**The complete software gate remains blocked by an existing unrelated Python
cleanup timeout.** The first broad Python invocation exits 1: the virtualenv
lacks PyYAML and the cleanup test times out. Using already-installed system
PyYAML via `PYTHONPATH` resolves the import without installation. The corrected
`python3 -B -m ci.run_python` run executes 209 tests: 208 pass and the unchanged
`test_clean.CleanTest.test_path_overrides_cannot_redirect_deletion` times out at
30 seconds for literal `$(shell false)` path overrides (exit 1). The retained V8
`trial3-stage-control/python-all.log` records the same failure. An isolated retry
with a minimal environment also times out. No cleanup source, timeout or assertion
is changed. This prevents claiming that all available software checks pass.
Per the requested stopping rule, no synthesis is requested or run.

## Physical consequences and manual build

The 128 selected scalar chains introduce 1280 payload bits and 128 valid bits
before synthesis, excluding assertion-only state. Actual LUT/FF utilization,
placement, routing congestion, and timing need new Vivado measurements. Queue
storage and arithmetic/BRAM/DSP architecture are unchanged. The reverse ready
path remains combinational through the elastic stage. Extra local data/control
paths can create hold-fixing work, and extra registers can increase clock/reset
load and congestion. Neither setup closure nor hold closure follows from adding
registers. The reported Conv cache/MAC family is not cut by this change, and
other paths may remain limiting. One-packet-per-cycle local throughput is preserved; model-cycle and
occupancy effects must be read from the measured results above.

The existing manual command, **not executed by this experiment**, is:

```bash
make fpga-build MODEL=mnist PARALLELISM=32 DUALPORT=true PIPELINING=1 \
  FPGA_THREADS=8 FPGA_SYNTH_THREADS=8 FPGA_IMPL_THREADS=8
```

Accept only final legal routed evidence: WNS > 0 (preferably >= +0.2 ns),
TNS = 0, WHS >= 0, THS = 0, and no pulse-width or routing failures, under the
unchanged Mini clock, pin, and asynchronous-I/O constraints.
