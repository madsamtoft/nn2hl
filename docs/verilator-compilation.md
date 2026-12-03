# Verilator compilation measurements

Measured 2026-10-27 on an ARM64 Mac with 8 GiB RAM and eight logical CPUs:
Verilator 5.044, Apple Clang 21.0.0, Java 17.0.18, ChiselTest 0.6.2.
Scope: saved `simple_mnist_int8`, P=1, integer references, precision 32/24,
verification assertions enabled, no waveform tracing. No hardware sources,
operators, model data or reference checks were changed for these measurements.

Separate compilation reduces the generated-model compiler's peak RSS, but is
slower than aggregate compilation for this small model. C++ compilation dominates;
Verilation and linking are small. Limiting compiler concurrency produces the
largest reduction in native-build memory.

## Prerequisites and identity

The original logs in `build/verilator-compilation/simple-mnist-{baseline,selected}.log`
stop at missing `artifacts/simple_mnist_int8/model.json`. They establish the
required model name, integer reference source and precision, but contain no
historical artifact hashes. The full prerequisite set is:

- `artifacts/simple_mnist_int8.onnx`, exported by QAT, with its export manifest;
- extracted `model.json`, `conv_weight.hex`, `conv_bias.hex`, `fc_weight.hex`
  and `fc_bias.hex` under `artifacts/simple_mnist_int8/`;
- the matching schema-v2 `reference.json`, model input/output and all six
  expanded nodes' input/output vectors under `verification/vectors/simple_mnist_int8/`.

These files were present when the continuation began. Strict preflight validated
20 hashed files, six expanded nodes and index 0 with no missing guarantees.
The existing cohort was preserved; no additional training, extraction or reference
generation was needed. Its seed is unspecified (`null`), so the saved vector
identity, rather than a seed, fixes the benchmark input.

| Identity | SHA256 |
| --- | --- |
| ONNX | `5369df363d31f84bc4b59de753198741e51ec55efa543d6c10bd9a71fa58ca90` |
| Extracted model JSON | `cf0dfa2d9b38ed9defd20c8d4e092cc8b4b8b7483056bda8537a7b5967539dd1` |
| Reference manifest | `9ce767d757ebb67f5e497a4a68f23ff40e7d602bc64534510659df04fb45a75f` |
| Expected output | `7453f64b25a9efb2936452a256ebcc5c81469bd924873c05b86cfc14979b62c3` |
| Generated SystemVerilog, identical in every measured configuration | `0d560ed470745ca4f98a4da85707d1c9a33ebcee9add329ebe119034e90a1f36` |

The manifest binds all four parameter files and all vectors individually. A full
artifact hash snapshot is in `build/verilator-compilation/measurement/artifact-identity.json`.
The final check rehashed that snapshot to confirm the data stayed unchanged.

## Method

Every measurement ran the existing `top.ModelTopTest` through sbt and
`SimulationBackend`; no standalone simulator or modified generated code was used.
Benchmarks selected the ordinary reference case with `-- -z reference` and checked
the ScalaTest XML for exactly one successful, unskipped test. The full two-case
suite was subsequently run through the normal Make entry point.

Temporary wrappers in `build/verilator-compilation/measurement/` recorded actual
Verilator, Make, compiler and linker processes. The Make wrapper supplied the
experimental `VM_PARALLEL_BUILDS=0/1`, disabled `OBJCACHE`, and timed the real
compiler/linker. `CCACHE_DISABLE=1` also applied to all measured configurations.
The original aggregate configuration was reproduced with split thresholds 0 and
`make -j8`, matching the uncapped JVM's processor count; it had only five runnable
compiler units. Additional aggregate runs at one/two jobs isolate concurrency.
No changes to the backend were needed to select these experimental combinations.

All measurements used fresh native object directories: ChiselTest deletes them
before each uncached simulation. An initial unreported warm-up loaded the Scala
and compiler toolchains. Two measured rounds reversed the configuration order;
one-job aggregate runs were added afterward. The one-job unsplit separate build
was repeated a third time to investigate an outlier. No simulator builds ran
concurrently. These are cold **native-object/compiler-cache** builds, with ordinary
OS filesystem caching; filesystem caches were not purged.

Native compilation time is Verilator wall time plus Make wall time. C++ time is
the union of compiler/PCH process intervals, not their summed CPU time; Make
startup, archive operations and gaps account for the remaining native time.
End-to-end time also includes sbt startup, elaboration, JNA loading and testing.

Simulation time is the existing JNA context's lifetime from constructor return
through `finish` return, measured by a temporary Java agent. It includes reset,
test assertions, handshaking and JVM overhead, and excludes compilation and JNA
loading. The agent adds two timing events per context and does not instrument
individual simulation calls. CPU caps also affect the JVM, so runtime differences
cannot be attributed solely to generated C++ splitting.

Compiler peak RSS comes from macOS `wait4` resource accounting. Native-build and
whole-test peaks are concurrent process-tree RSS sampled every 100 ms, including
measurement wrappers. Shared pages can be counted more than once; sampled peaks
can miss brief spikes. These are RSS measurements, not exclusive physical-memory
footprints. Tables report the maximum memory observed across repetitions.

## Compilation and simulation time

Times are seconds; central values are medians. Two runs per row except the
three-run unsplit separate/one-job row. The native range retains all measurements.

| Compilation | Split | Jobs | Native median (range) | Verilator | C++/PCH | Link | Simulation median (range) | End-to-end |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Original aggregate | 0 | 8 | 4.985 (4.587–5.382) | 0.264 | 4.497 | 0.078 | 3.961 (3.960–3.962) | 23.158 |
| Aggregate | 0 | 2 | 5.751 (5.731–5.770) | 0.294 | 5.036 | 0.084 | 4.127 (4.008–4.246) | 21.968 |
| Aggregate | 0 | 1 | 7.689 (7.269–8.109) | 0.236 | 6.791 | 0.082 | 3.967 (3.898–4.037) | 24.978 |
| Separate | 0 | 1 | 11.764 (10.771–15.523) | 0.276 | 10.292 | 0.108 | 4.492 (4.055–6.469) | 29.762 |
| Separate | 0 | 2 | 6.741 (6.206–7.276) | 0.344 | 5.936 | 0.097 | 4.916 (4.545–5.286) | 24.676 |
| Separate | 5000 | 1 | 10.568 (10.280–10.855) | 0.242 | 9.238 | 0.082 | 3.853 (3.829–3.876) | 28.753 |
| Separate | 5000 | 2 | 6.712 (6.705–6.720) | 0.266 | 5.941 | 0.083 | 5.415 (4.207–6.623) | 25.959 |

The 15.523-second outlier spent 7.03 seconds compiling the common
`verilated.cpp` runtime, versus 2.41 seconds in the first run. That file is
unchanged by model splitting. The third run took 11.764 seconds overall; the
outlier is retained rather than treated as evidence that threshold 0 is slower.
Simulation times also vary enough that these runs do not establish a simulation
speed benefit or regression from splitting.

## Memory and generated structure

Memory values are MiB, using 1 MiB = 1048576 bytes.

| Compilation | Split | Jobs | Any C++ compiler peak | Generated-model compiler peak | PCH compiler peak | Native-build tree peak | Whole-test tree peak |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Original aggregate | 0 | 8 | 216.2 | 145.5 | — | 770.8 | 1058.4 |
| Aggregate | 0 | 2 | 215.3 | 151.7 | — | 393.7 | 968.1 |
| Aggregate | 0 | 1 | 219.8 | 149.4 | — | 253.4 | 1145.0 |
| Separate | 0 | 1 | 219.2 | 105.3 | 130.8 | 253.9 | 1028.7 |
| Separate | 0 | 2 | 217.2 | 105.8 | 133.4 | 391.2 | 701.1 |
| Separate | 5000 | 1 | 210.9 | 102.4 | 132.0 | 234.5 | 798.2 |
| Separate | 5000 | 2 | 216.0 | 103.1 | 131.3 | 403.4 | 865.0 |

The common runtime compiler accounts for the largest individual C++ process.
Splitting lowers the generated-model compiler peak without eliminating that
runtime cost. Whole-test RSS also includes independently varying JVM memory;
it is not a direct measure of compiler memory savings.

| Structure | Aggregate, split 0 | Separate, split 0 | Separate, split 5000 |
| --- | ---: | ---: | ---: |
| Verilator-generated C++ files, excluding aggregate includer | 5 | 5 | 6 |
| Independent generated-model compilation units | 1 | 5 | 6 |
| Total C++ units, including harness and three runtime files | 5 | 9 | 10 |
| Additional PCH compilations | 0 | 2 | 2 |
| Largest generated C++ source, bytes | 271305 | 271305 | 197082 |
| Total generated C++ source, bytes | 426044 | 426044 | 427527 |
| Total generated headers, bytes | 39411 | 39411 | 39687 |
| Largest generated header, bytes | 33713 | 33713 | 33989 |
| Aggregate `__ALL.cpp` compiled | Yes | No | No |

`__ALL.cpp` is an includer: its small on-disk size does not represent the source
volume processed in its translation unit. `__ALL.a` is the ordinary object
archive and remains in every configuration. Threshold 5000 creates one additional
model source and lowers the largest source by 27%; it is an operation threshold,
not a byte-size limit. No hierarchy or trace splitting was needed.

## Repeated builds, correctness and selected defaults

A direct Make invocation against the last completed aggregate build was a no-op:
0.021 seconds and zero compiler/linker invocations. This warm Make result is
separate from the cold table. Repeating `ModelTopTest` still rebuilt every native
unit because the test does not enable ChiselTest's opt-in simulator cache.

Every measured configuration passed all ten exact output comparisons against
the same saved integer vector:
`[-128, -111, -95, -128, -128, -61, -128, -128, -128, -128]`.
Each reported 156862 hardware execution cycles and 157659 transaction cycles.
Generated SystemVerilog, reference manifest and output hashes matched throughout.
No provenance or assertion bypass was used.

The final uninstrumented entry point,
`make test-model MODEL=simple_mnist PARALLELISM=1`, passed both ordinary and
deterministic stall/reset cases with the selected defaults. Stress seeds 24302
and 51967 each completed three transactions, with partial-input, active-execution
and held-final reset cancellation, repeated inference and output backpressure.
ScalaTest reported two successes and no failed, canceled, ignored or pending
tests. Its full log is `build/verilator-compilation/simple-mnist-final-full.log`.
The final direct-sbt `SimulationBackendSpec` also passed both cases without a
job-count override, checking the new one-job default, separate objects, effective
split flags and single-threaded native context. Strict model preflight passed
again afterward; `git diff --check` was clean.

Retain separate compilation and threshold **5000**. This modestly bounds model
functions/source units while preserving the existing ChiselTest interface. It
is a memory-oriented choice, not a demonstrated compilation speedup for this
small model: aggregate compilation at one job was faster with a similar overall
native-build peak. Its generated-model compiler was nevertheless larger, and
the measurements do not establish how aggregate compilation scales to larger
models.

Change the default compiler job count from **two to one** for the limited-RAM
host. In the split configuration, one job reduced the maximum observed native
RSS from 403.4 to 234.5 MiB (42%) while increasing median native build time from
6.712 to 10.568 seconds (57%). Two jobs remain an explicit performance override.
For subsequent larger-model testing, begin with:

```bash
make test-model MODEL=<model> PARALLELISM=1 VERILATOR_OUTPUT_SPLIT=5000 VERILATOR_JOBS=1
```

Increase to two jobs after measuring that model's memory use. No larger-model
performance, FPGA timing or physical implementation claim follows from this
`simple_mnist` benchmark.

Raw events, exact command arrays, per-run XML/logs and summaries are under
`build/verilator-compilation/measurement/`; `results.json` contains every run
and aggregate, and `commands.json` contains the full Verilator/Make arguments.
The initial missing-artifact logs remain alongside the final functional log.

## Phase 1 test consolidation measurements (2026-10-29)

Implemented only C1, C2 and C5 from [the coverage audit](test-coverage-audit.md).
Production modules, model-reference suites, backend configuration and CI cleanup
are unchanged. Each operator now compiles once; the executor main matrix compiles
once per P/pooling pair, resetting before each independent schedule while keeping
two consecutive, changed-input inferences inside each schedule.

One local before/after run used ARM64 macOS, Java 17.0.18, sbt 1.12.15,
Verilator 5.044 and Apple Clang 21. The four suites ran serially in separate forked
JVMs, with cold native outputs and `CCACHE_DISABLE=1` in both runs. Exact flags:

```bash
sbt -Dsimulator=verilator -DverilatorJobs=1 -DverilatorOutputSplit=5000 \
  -Dnn2hl.verify=true -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 \
  -Dnn2hl.ciResults=<absolute-results-directory> 'testOnly <suite>'
```

Each successful process was followed by the existing
`ci.simulation_artifacts.complete_suite` report validation/archive/cleanup.
Existing simulator evidence was moved aside first. Separate C++ compilation,
split 5000, single compiler job, context header, threads=1 and existing waveform
annotations remained enabled. No dependency installation, training, reference
regeneration, full CI regression or FPGA work was performed.

| Target | Simulation elaborations / native builds before → after | Original scenarios before → after | ScalaTest cases before → after |
| --- | ---: | ---: | ---: |
| ReLUTest | 10 → 1 | 10 → 10 | 10 → 1 |
| FlattenTest | 10 → 1 | 10 → 10 | 10 → 1 |
| ReshapeTest | 11 → 1 | 11 → 11 | 11 → 1 |
| ParallelExecutionSpec main matrix | 16 → 8 | 16 → 16 | 16 → 8 |
| Targeted total | **47 → 11 (36 fewer)** | **47 → 47** | **47 → 11** |

Counts above were observed from lowered FIRRTL and completed native executable
creation events (path plus modification time), rather than inferred solely from
ScalaTest counts. The full executor suite also ran its unchanged cases: 32 → 24
registered cases, with internal multiple-build loops and structural checks retained.
Across all four suites, 63 → 27 cases passed, without skips or failures.
CI discovery still lists the same 47 suites (44 non-model); its nonempty/report
checks contain no fixed operator case counts to change. The audit's historical
421 non-model registered cases become 385; model case expectations remain unchanged.

| Complete suite | JUnit elapsed seconds before → after | Sampled simulator disk peak MiB before → after | Sampled process-tree RSS peak MiB before → after |
| --- | ---: | ---: | ---: |
| ReLUTest | 145.414 → 16.266 | 353.6 → 35.1 | 971.7 → 666.4 |
| FlattenTest | 107.512 → 12.489 | 343.1 → 34.3 | 768.9 → 650.1 |
| ReshapeTest | 118.768 → 12.509 | 377.4 → 34.3 | 896.0 → 891.4 |
| ParallelExecutionSpec | 576.894 → 453.694 | 1203.7 → 878.2 | 629.2 → 891.8 |
| Elapsed total | **948.588 → 494.958 (47.8% lower)** | | |

Whole sbt-process wall time summed over the four suites was 1021.9 → 528.0 seconds,
including startup and Scala compilation. The first before run compiled 57 test
sources and the first after run compiled five changed/new sources; JUnit time
excludes that difference. Resource samples were taken every two seconds, using
allocated simulator file blocks and summed RSS of the sbt process tree. These
are sampled peaks, not instantaneous maxima or isolated compiler RSS. In
particular, the executor RSS increased; no consistent memory reduction is claimed.
Cleanup returned measured simulator storage to zero after every successful suite.
Single-run local elapsed improvements are not hosted CI predictions.

Coverage retained and deliberate differences:

- All original shapes, lengths and scenario labels remain, including random
  shapes. Suite-local seed-42 generators reproduce the isolated baseline inputs
  independently of discovery/filter order. Failure clues include the original
  scenario and repetition; scenario completion is logged inside each shared case.
- ReLU keeps all 10 shape scenarios. Only the 5408-element workload changes from
  24 random tensors to two. Other shapes retain 24 tensors each: 240 → 218 random
  tensors, plus a new seven-value held-transfer tensor containing INT32_MIN,
  INT32_MIN+1, -1, 0, 1, INT32_MAX-1 and INT32_MAX. Omitted repetitions still consume
  their original random draws so later retained inputs remain identical. Random
  element comparisons fall from 134304 to 15328, plus seven explicit boundaries;
  this deliberately reduces repeated random volume, not a unique assertion type.
- Flatten retains 100 original tensors / 810 element comparisons; Reshape retains
  110 / 1710. Each adds a five-value signed tensor. The new scalar helper checks
  valid, backpressure, exact values, lane masks and last on three held cycles and
  on acceptance of every packet, including the final packet. Existing always-ready
  ordering/mask/final-transfer checks remain unchanged.
- The executor keeps all P={1,2,4,8}, pooling=false/true and stalled/unstalled
  schedules: 16 schedules, 32 full inferences, 5792 input elements and 5120 exact
  output comparisons. All **32 main-matrix BENCH records match byte for byte**
  before/after, including cycles, stage cycles, lane counts, conflicts, stalls and
  physical traffic. The `exercise` driver and its exact output, metadata, held
  payload, stage completion, drained/commit and traffic assertions are unchanged.
  Reset separates schedules, not the two consecutive inferences within a schedule.
- ScalaTest reports one failure boundary per consolidated case; scenario-level
  registered results are replaced with logged labels and failure clues. Assertions
  are not individually counted by ScalaTest; passing case/scenario/transfer counts
  above do not pretend to be an instrumented assertion-invocation total.

Local raw logs, JUnit reports, two-second resource measurements, one-second native
creation events and measurement scripts are retained under
`build/phase1-benchmark/`. The native event sampler missed one short-lived
executable event in an unchanged view loop in each run (66/67 and 30/31 full-suite
simulation constructions observed). Every targeted event in the 47 → 11 table was
captured. FIRRTL replacement events captured all 67 → 31 simulation constructions;
12 successful structural elaborations and three rejected invalid-P constructions
in the executor's unchanged structural cases are separate from native builds.

Focused follow-up regressions passed under the same Verilator/verification flags:
`generator.SchedulingPlanSpec` (10 cases), `model.TensorViewSpec` (6 cases, including
its internal P/view variants), `testutil.SimulationBackendSpec` (2 cases) and
`testutil.TensorTransferSpec` (4 cases). Report validation confirmed all 27 affected
and 22 related current cases passed without skips/failures. `sbt ciDiscover` and
`ci.run_scala.check_discovery` matched all 47 reviewed suite names. No CI inventory
or runner changes were needed. `git diff --check` passed. The original pre-existing
simulator outputs were restored after all runs; their contents were not cleaned.
