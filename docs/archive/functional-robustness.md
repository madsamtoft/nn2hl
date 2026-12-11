# Complete-model functional robustness

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

This milestone exercises the existing `ModelTop` tensor interface at P=1/2/4.
Production hardware, arithmetic, existing model artifacts and FPGA constraints are unchanged.
Simulation evidence is separate from FPGA timing and UART/board verification.
The development roadmap is [notes/TODO.md](development-roadmap-2026-10-17.md).

## Previous versus new coverage

Focused suites already exercised independent lane stalls, fabric conflicts,
reservations, synchronous responses, layouts, partial lanes and reset/restart.
They remain the appropriate tests for those component contracts. Previously,
`ModelTopTest` loaded saved vectors, drained exact outputs, and could repeat
inferences, but did not deliberately sustain protocol stalls or abort inference.
Its input helper could wait forever; the output bound covered waiting but did
not bound every accepted transfer.

The ordinary saved-vector test remains a separate test with the same handshake
clocks. A second test adds deterministic stress without VCD or performance
claims. Both use the selected model and the same saved integer inputs/outputs;
no reference computation or tolerance is added to Scala.

| Scenario | Previous complete-model coverage | New coverage |
| --- | --- | --- |
| Input loading | Contiguous valid, unbounded readiness wait | Seeded 0–3-clock bubbles; bounded readiness waits |
| Delayed readiness | Respected implicitly | Present next inference's first packet while previous final output is held; keep valid/data/metadata stable until acceptance |
| Output stalls | No sustained injected stalls | Hold every response 17–25 clocks, final response 37–45 clocks |
| Repeated inference | Depends on requested vector count | Two completed inferences without reset, followed immediately by a third inference aborted at its final response |
| Reset | Startup only | Cancel partial loading, loaded active inference, and a stalled final response after earlier outputs have been accepted |
| Reload after reset | Not deliberately exercised | Check no output during a 13-clock reset-recovery guard or input reload; verify the next complete result exactly |
| Final packets | Saved shape only | MNIST has 10 outputs; saved pooling fixture has 63, giving partial final packets at P=2/4 |
| Extra/stale outputs | Immediate idle check | Exact packet scoreboard plus 17-clock ready-high quiescence check after final completion |
| Progress failure | Output wait watchdog | All input/drain clocks, computation polling, stalls and recovery guards bounded; four direct helper regressions exercise failure paths |

The scoreboard checks accepted output order, data, packed lane masks and final
metadata against the saved vector. Exactly one accepted final marker is required
for each completed inference; the canceled final response must remain unaccepted.
Held payload checks include invalid lanes, the complete lane mask and `last`,
and require valid to remain asserted. Existing verification assertions check
internal protocol contracts each clock when `nn2hl.verify=true`.

## Deterministic schedules and saved data

Each stress test runs two independent local Scala RNGs. Only protocol delays
are randomized; input tensors and expected results remain the saved references.

| P | Schedule seed A (`0x5eed + P`) | Schedule seed B (`0xcafe + P`) |
| ---: | ---: | ---: |
| 1 | 24302 | 51967 |
| 2 | 24303 | 51968 |
| 4 | 24305 | 51970 |

Per schedule: abort a half-loaded input; load a full input and reset after
8+P clocks of active execution; complete vectors A and B without reset while
offering the next request early; abort A at its held final output; reload and
complete B. Each schedule requires three completed inferences, observed input
bubbles and readiness waits, and at least 148 held-final clocks across its
four drains. Stage/reset information and exercised counters are logged.

The saved MNIST manifest has seed 42 and one vector (`000`), reused as A/B.
The pooling manifest has seed 42 and two vectors (`000`, `001`); their expected
outputs differ at 37 of 63 elements. This gives stronger stale-result detection
than replaying identical results. The active-reset test observes the public
interface, not the exact internal bank issue cycle; the final-response reset
has an explicitly observed outstanding tensor response.

## Bounds and failure diagnostics

`TestUtils.sendTensor` now takes optional `maxCycles` and `clue` arguments.
Existing callers get a finite one-million-clock default; complete-model tests
use `ceil(inputElements/P)*16 + 256`. `receiveTensor` checks its budget before
every step, including clocks accepting outputs. These checks add no clocks.
The ordinary model test retains its fallback-aware execution bound.

Stress loading has the same input bound. Each drain has the conservative scalar
model bound times two, plus 4096 clocks and 64 clocks per output packet for the
explicit stalls. Only initial computation is polled in batches of at most 1024
clocks, with input invalid and output backpressured so no packet can be accepted
unobserved. Subsequent responses and all holds are checked one clock at a time.
Reset/recovery and completion guards have fixed finite bounds.

Failure messages identify model, P, schedule seed (or `unstressed` and vector
index), phase, elapsed/budget clocks, accepted packet counts, and interface
valid/ready, data, lane masks and final flags. Stress messages also report the
number of accepted final markers. The ordinary drain clue carries the complete
input count. These are transaction diagnostics, not private RTL probes.

`testutil.TensorTransferSpec` verifies blocked loading, delayed readiness with
unchanged cycle counts, missing output, and budget exhaustion with continuously
available transfers. Expected watchdog failures are intercepted inside these
four passing test cases.

## Reproduce without regenerating artifacts

From the repository root, with the documented sbt/Verilator environment:

```bash
sbt -Dsimulator=verilator "testOnly testutil.TensorTransferSpec"

# Repeat with P=2 and P=4, using the identical files.
sbt -Dsimulator=verilator -Dnn2hl.verify=true \
  -Dmodel=mnist_int8 -Dtests=1 -Dparallelism=1 \
  -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 \
  "testOnly top.ModelTopTest"

sbt -Dsimulator=verilator -Dnn2hl.verify=true \
  -Dmodel=parallel_pool_int8 -Dtests=2 -Dparallelism=1 \
  -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 \
  "testOnly top.ModelTopTest"
```

`-- -z deterministic` selects stress alone; `-- -z reference` selects the
ordinary saved-vector test. `make test-model` runs both at P=1/2/4. Its reported
`Measured cycles` still comes only from the ordinary test; stress results use
`STRESS` records. Other existing P settings retain their original saved-vector
test without extending stress to P=8/P=16.

CI registers the helper suite and invokes the existing synthetic mixed-chain
model at P=1/2/4, using the same two-vector fixture archive. The existing P=1
ONNX and Softmax selections remain. `ci.run_scala --parallelism` accepts 1/2/4
and writes separate result directories per P. This does not require additional
training or a new fixture generator.

## Validation record

Validated locally on 2026-10-17 with macOS 26.5.2, Java 17.0.18, sbt 1.12.15,
Verilator 5.044 and precision 32/24. Every model run enabled `nn2hl.verify`.
The two schedules each complete three scored inferences per model/P, in
addition to canceled transactions. The ordinary saved-vector test remains exact.

| P | MNIST ordinary cycles | MNIST stress | Pool ordinary cycles, vectors 000/001 | Pool stress |
| ---: | ---: | --- | --- | --- |
| 1 | **4,701,797** | Both schedules pass | 680 / 679 | Both schedules pass |
| 2 | **2,346,486** | Both schedules pass | 332 / 333 | Both schedules pass; partial final packet |
| 4 | **1,173,628** | Both schedules pass; partial final packet | 178 / 179 | Both schedules pass; partial final packet |

This is 12 passing configured complete-model test cases across six model/P
configurations, including 36 completed stressed inferences. All 74 preexisting
MNIST/pooling artifact/reference files rehash identically after the runs.
The four watchdog helper cases pass; the CI workflow/runner Python regressions
pass 8/8. Compiled suite discovery matches the reviewed inventory.

The newly selected CI entry points were also run locally at P=2 and P=4:
**14/14 passing cases each**, comprising loader, all 11 expanded nodes (two
vectors per node), and ordinary plus stressed complete-model inference. The
existing `ci_chain_int8` definition was prepared only because its local artifacts
were absent; no production artifact was retrained or regenerated. At P=4 its
three outputs exercise fewer outputs than lanes. Its integer and ONNX references
use the existing deterministic generator and pass the CI provenance preflight.
These local runs do not establish a hosted CI or cold-cache toolchain result.

Evidence is isolated under `build/functional-robustness/`: `input-identities.json`,
`matrix-results.json`, `*-command.json`, model logs, copied `*-reports/` JUnit
files, helper/Python logs and `acceptance.json`. CI entry-point reports are in
`build/ci-results/model-ci_chain_int8-integer-p{2,4}/`. These ignored local files
need separate archival when sharing results. The retained MNIST cycle counts
are checked against the requested baseline by the saved matrix runner.

No reproducible production hardware defect was discovered. No production Scala,
RTL resources, arithmetic, quantization, scheduling, banking or FPGA constraints
were modified. An initial test-driver budget failure was corrected by batching
only initial computation rather than adding a 1024-clock wait per output packet;
it was not a hardware defect or a relaxed numerical check.

## Remaining functional verification gaps

- Broader model/input diversity: the production MNIST stress run reuses its one
  saved vector. MLP, denoiser and GAN generator verification remain separate
  roadmap tasks; the pooling and CI fixtures are synthetic model data.
- Multi-axis/grouped Softmax, additional layout/quantization combinations and
  alternate numerical precision are not established by this milestone.
- The original stale-index/provenance gap was subsequently closed by the
  [reference provenance milestone](reference-provenance.md). The robustness
  measurements above preserved input identities externally; the new strict
  workflow and explicitly labeled legacy policy are separate evidence.
- Reset schedules target externally observed loading, active execution and held
  responses. They do not exhaustively select every internal issue/commit edge;
  existing focused suites retain responsibility for those component cases.
- The finite schedules and guards do not establish exhaustive protocol proof,
  FPGA timing, UART/board correctness or hosted CI execution.
