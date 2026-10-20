# Monolithic Scala test execution — 2026-10-18

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

## Failure and reproduction

The [architecture audit](architecture-audit.md) recorded a native abort after
286 reported passing tests, during ReshapeTest, followed by a stalled sbt
parent. Its log is `/tmp/nn2hl-audit/baseline-unit.log`; it does not preserve
the full original shell command. The current supported equivalent reproduces
the same mechanism and completion count:

```bash
python3 -B -m ci.generate_models
python3 -B -m ci.check_references
python3 -B -m ci.run_scala unit
```

Run from the repository root. No saved artifacts were present at the start of
this investigation, so the existing CI generator prepared synthetic fixtures
and strict seeded references without training or legacy migration.
`ci.run_scala unit` discovers all 44 compiled suites, then selects the reviewed
41 standalone suites (351 cases) in one forked test JVM. Before repair its
test command explicitly set `Test / parallelExecution := false`.
The exact expanded subprocess arguments are recorded in the resource logs.

Environment: macOS 26.5.2 arm64, eight host CPUs, 8 GiB RAM; Temurin Java
17.0.18+8, sbt 1.12.15, Scala 2.13.14, Chisel 3.6.1, ChiselTest 0.6.2,
ScalaTest 3.2.15, JNA 5.13.0, Verilator 5.044 and Apple Clang 21.0.0
(`clang-2100.1.1.101`; the system `g++` driver invokes this Clang).
The Python fixture/CI wrapper interpreter is 3.13.12.
The test JVM retained `-Xmx4G` and ordinary JVM thread settings. The baseline
CI-wrapper sbt launcher used `-Xms1024m -Xmx1024m -Xss4M`; direct validation
commands below use `-J-Xms256m -J-Xmx1G` for the sbt parent only. The test JVM
has no `ActiveProcessorCount` override. `kern.num_taskthreads` is 2,048,
`kern.maxprocperuid` is 1,333, and the shell open-file limit is 1,048,576.
No limits, heap sizes, dependencies or simulator versions were raised.

## Established cause

The reproduction aborted during RequantizeTest after **286 reported passing
cases**, with 267 cases attested by 31 completed JUnit suite reports. The
remaining suite report was incomplete. There was no final runner summary;
the native process aborted during the next simulator construction:

```text
pthread_create failed
Warning: Unable to read from client, please check on client for futher details of the problem.
```

Both the original and reproduced macOS crash reports record **exactly 2,048
threads** and SIGABRT. Of those, 2,008 and 2,007 respectively have Verilator
worker-loop stacks. Their faulting stacks agree; the model differs with
suite order:

```text
__pthread_kill
pthread_kill
abort
VlWorkerThread::VlWorkerThread(VerilatedContext*)
VlThreadPool::VlThreadPool(VerilatedContext*, unsigned int)
VerilatedContext::addModel(VerilatedModel const*)
VReshape::VReshape(...)        # original; VRequantize in the reproduction
sim_state::sim_state()
sim_init
Java_com_sun_jna_Native_invokePointer
```

The reports are `java-2026-10-17-222153.ips` (PID 84447) and
`java-2026-10-18-025537.ips` (PID 24601), copied into the investigation log
directory. A pre-abort native sample shows idle `VlWorkerThread::dequeWork`
stacks from already completed simulations. At roughly 404 OS threads,
`jcmd Thread.print` listed only 16 Java-managed threads. OS thread counts grew
with simulator constructions, while heap usage remained below the 4 GiB bound.

ChiselTest 0.6.2 loads a uniquely named native library for each simulation.
Its JNA finish path calls the harness finish function and `NativeLibrary.close`;
it is not missing a Scala-level finish call. On this macOS combination the
default-context worker pools remain alive despite that close. Verilator 5.044
initializes context parallelism from the host CPU count and allocates seven
workers when a model is added on this eight-core host. Generated model code
already reports `threads() == 1`: these workers do no useful model execution.
The [upstream context API](https://github.com/verilator/verilator/blob/v5.044/include/verilated.h)
distinguishes context threads from model threads and requires configuring the
context before adding a model. ChiselTest sources were inspected from its
cached `chiseltest_2.13-0.6.2-sources.jar`.

A focused native probe independently observed context counts `[8,8,8,8,8]`
before repair. ReshapeTest passed all 11 cases in that same short run: Reshape
itself is not the cause. After repair the probe observes `[1,1,1,1,1]` and the
two-suite selection passes all 13 cases. A first implementation attempt exposed
annotation reordering (`[8,1,1,1,1]`); consolidating C++ flags into one annotation
ensures setup precedes caller headers. That corrected implementation is the
one used for the complete validation runs.

These observations rule out excessive simultaneous Scala suites, a particular
operator, leaked Java executors, orphan simulator subprocesses and heap
exhaustion as the mechanism of this abort. The original invocation was already
serial. Changing suite order changes the last operator, not the failure count.
No numerical, shared-artifact or temporary-path mismatch preceded either abort.

## Focused changes

| File | Reason |
| --- | --- |
| `src/test/scala/testutil/SimulationBackend.scala` | Preserve caller C++ flags, force-include context setup before caller headers, and explicitly select single-threaded native models. Preserve backend selection, aggregate-build workaround, assertions and tracing. |
| `src/test/resources/testutil/verilator-context.h` | Use public `defaultContextp()->threads(1)` during native library initialization, before model construction. Prevent unused worker allocation rather than accumulating pools until JVM exit. |
| `src/test/scala/testutil/SimulationBackendSpec.scala` | Observe actual native context counts during initialization, retaining registered-value and aggregate-build checks. This regression fails before the fix without exhausting the machine. |
| `build.sbt` | Own serial suite execution centrally; retain one forked JVM and existing heap settings. |
| `ci/run_scala.py` | Remove the redundant session-level serial override so CI tests the shared build policy. Discovery/report/provenance guards remain strict. |
| Root `Makefile` | Serialize explicit test/verify/coverage goals, including `make -j`, so separate sbt processes do not compete over shared outputs. Hardware `PARALLELISM` is independent. |
| `tests/test_makefile.py` | Command-recording regression demonstrates overlapping test goals before repair and ordered sbt start/finish events afterward. |
| `docs/testing.md` | Document the single-invocation complete suite and host-resource policy. |

No production Chisel, arithmetic, model execution, Python numerical reference,
UART/clock/reset or Vivado source was changed. Existing user changes were
retained. There are no new concurrency knobs, custom schedulers, retries,
sleeps in production/test execution, suite filters or per-suite JVM grouping.
The existing command stub's deliberate delay also covers simulated sbt commands
so its concurrency regression can observe overlapping processes.

## Validation

The originally failing command now passes all **351 cases / 41 suites** in
one test JVM. Two independent plain `sbt test` invocations, with the identical
configuration below, each pass all **365 cases / 44 suites**, including the
three model suites. Each run used exactly one forked test JVM. Both have
identical per-suite counts and all 24 named P=1 model/node cycle measurements.
All runs of the final repair have zero failures, errors, suite aborts,
cancellations, ignored/pending cases or skips.

| Run | Passed cases / complete suites | Wall seconds | Peak sampled test-JVM threads | Peak sampled process-tree RSS (MiB) |
| --- | --- | ---: | ---: | ---: |
| Original-command reproduction | 286 reported; 267 in 31 closed reports; native abort before final summary | 366.55 | 2,002 (2,048 at crash) | 1,087.8 |
| Repaired original command | 351 / 41 | 873.25 | 49 | 1,282.7 |
| Complete `sbt test`, first run | 365 / 44 | 422.23 | 49 | 937.9 |
| Complete `sbt test`, repeat | 365 / 44 | 391.94 | 49 | 1,054.0 |

The original command planned 351 cases in 41 suites; its native abort prevents
a final executed/failed/skipped summary. The 286 completions are observed
passing test events, not a claim that the incomplete run finished successfully.
Resources were sampled every five seconds across each command's process tree,
including sbt, its test JVM and native compiler children. Whole-tree peak thread
counts were 2,064 before repair, 137 for the repaired standalone run, and
126/128 for the complete repeats. Wall times include startup and compilation.
Suite orders and native compilation work differ; no speedup claim follows
from comparing an aborted selection with a complete run.

Diagnostic runs used a 30-minute watchdog and 7 GiB process-tree RSS guard,
with only one Scala invocation active at a time. After the reproduced native
abort, the watchdog terminated the stalled sbt tree (exit 143) rather than
waiting indefinitely. Every monitored run, including that termination and
the passing runs, left zero observed live descendants.

```bash
sbt -J-Xms256m -J-Xmx1G -Dsimulator=verilator -Dmodel=ci_chain_int8 -Dtests=2 -Dparallelism=1 -DreferenceSource=integer -Dnn2hl.verify=true -DrequantizeFractionalBits=32 -DsoftmaxFractionalBits=24 ciDiscover test
```

The existing report checker validates exact suite sets, positive case counts,
complete case records and zero failures/errors/skips. Model node coverage is
exactly 11 cases, and complete-model coverage includes both ordinary reference
and deterministic protocol stress cases. The all-suite reports retain every
case from the independently validated standalone selection.

Additional completed checks; repaired selections have zero failures or skips:

| Selection | Cases / suites | Result |
| --- | ---: | --- |
| Native context probe plus Reshape, Verilator | 13 / 2 | Before: native probe fails, Reshape passes. After: all pass; context counts all 1. |
| Strict model/node/loader, P=2 | 14 / 3 | Pass, 71.20 s including wrapper/startup |
| Strict model/node/loader, P=4 | 14 / 3 | Pass, 146.44 s including wrapper/startup |
| Real Make model/node/operator goals, `-j4`, hardware P=4 | 136 / 16 | Pass, 156.44 s; exactly three sbt launchers, never overlapping |
| Focused memory/traversal/requantization/banked execution, Verilator | 62 / 4 | Pass, 91.29 s |
| Explicit Treadle backend/Reshape compatibility | 13 / 2 | Pass, 11.04 s; separate from the Verilator reliability evidence |
| Full Python discovery, including Make concurrency regression | 96 / 12 | Pass |

Commands beyond the complete invocation above:

```bash
python3 -B -m ci.run_scala model --parallelism 2
python3 -B -m ci.run_scala model --parallelism 4
make -j4 test-model test-nodes test-operators MODEL=ci_chain TEST_VECTORS=2 PARALLELISM=4
sbt -J-Xms256m -J-Xmx1G -Dsimulator=verilator -Dnn2hl.verify=true "testOnly memory.TensorMemoryTest controller.WindowControlSpec operators.RequantizeTest model.ParallelExecutionSpec"
sbt -J-Xms256m -J-Xmx1G -Dsimulator=treadle "testOnly testutil.SimulationBackendSpec operators.ReshapeTest"
python3 -B -m ci.run_python
```

The native probe/Reshape pair was also run with
`sbt -J-Xms256m -J-Xmx1G -Dsimulator=verilator -Dnn2hl.verify=true "testOnly testutil.SimulationBackendSpec operators.ReshapeTest"`;
the pre-fix run additionally set serial suite execution explicitly.

P=1/2/4 each retain 14 strict model/node/loader cases, 42 across configurations.
All **72 named model/node cycle measurements** (24 per P) match the corresponding
architecture-audit baselines exactly, including complete-model P=1 cycles
250/249. SHA256 checks confirm all 207 recorded production sources/resources,
model artifacts, fixtures and reference files stayed unchanged through the
complete repeats and focused checks. No assertions or meaningful coverage
were removed.

Native compilation under Make still uses ChiselTest's explicit processor-count
`make -jN` bound (eight locally), independently of the serialized sbt processes
and hardware lanes. GNU Make's existing forced-`-jN`/jobserver warning is visible
in these logs; it does not indicate overlapping Scala test invocations.

A separate bounded Linux check used the existing Ubuntu 24.04.5 amd64 image
under Docker, GCC 13.3.0, the generated BackendProbe C++ and Verilator 5.044
runtime sources, and the committed context header. Registered outputs
`0/37/92`, context count 1 and `/proc/self/status` OS thread count 1 all passed.
The container used two CPUs, 768 MiB, disabled networking and a 180-second
compile/run bound. No toolchain was installed. This is a native C++ smoke
check, **not a Linux Scala-suite or hosted GitHub CI run**: that image has no
Java, sbt or Verilator executable. Full local validation uses macOS/Clang.

Logs, per-run JUnit reports, exact subprocess/resource records, crash reports,
cycle comparisons and resource summaries are retained under
`build/ci-results/scala-monolithic/` (ignored generated evidence), with the
original diagnostic copies under `/tmp/nn2hl-scala-investigation/`.
`git diff --check` passes. No hosted CI job, full Linux Scala run, FPGA build,
or production-model retraining was performed for this test-infrastructure fix.
The measurements establish reliability for the exercised supported suite and
configuration; they do not prove every upstream native allocation is released
or compatibility with untested toolchain versions. Independent commands in a
shared checkout still need separate working directories or serial invocation;
the Make directive does not provide a cross-process lock. The existing
`make all` preparation/overlap caveat remains outside this repair.
