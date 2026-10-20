# Historical simulator compatibility validation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Recorded against the revisions, compilers and artifacts below. Current setup is
> described in testing (`testing.md`; historical path); these are historical reproduction notes.

## Verilator split-build compatibility

ChiselTest 0.6.2 supplies `-include V<top>.h` globally. Verilator 5.044's split C++ build then appends `-include V<top>__pch.h.fast` or `.slow`. GCC cannot consume a PCH after the first header's C++ tokens; those fallback text files do not exist even when their `.gch` files were generated successfully. This produces a missing-header compilation failure before reference comparison. See [GCC's PCH constraints](https://gcc.gnu.org/onlinedocs/gcc/Precompiled-Headers.html).

`testutil.SimulationBackend` therefore appends zero-valued `--output-split`, `--output-split-cfuncs`, and `--output-split-ctrace` options for Verilator, overriding suite-specific splitting requests. This selects an aggregate C++ build without the incompatible PCH rules. It leaves RTL, simulator backend, tracing, assertions, and reference coverage unchanged. Larger aggregate translation units can cost compiler memory/time; remove the workaround only after validating an updated ChiselTest/Verilator combination. Suites bypassing this helper do not receive the compatibility options.

Run the artifact-independent regression with:

```bash
sbt -Dsimulator=verilator "testOnly testutil.SimulationBackendSpec"
```

The test requests splitting at one operation, checks simulated behavior, and checks that the effective generated Makefile uses `VM_PARALLEL_BUILDS = 0`. CI includes it after operator tests. It reproduces the missing-PCH failure with the old helper and passes with the compatibility options on Linux/GCC. This is separate from the previously observed Verilator 5.052 `WData` harness incompatibility; keep the documented 5.044 toolchain for now.

The investigation used the same existing artifacts/vectors, Verilator 5.044, and GCC 16.2.1 for current code and an isolated archive of `50afdb0` (before `9278882`, `123c0d6`, and `237e7aa`). That earlier revision also failed `mnist` compilation while `simple_mnist` passed: the smaller model had `VM_PARALLEL_BUILDS = 0`, while the larger model had 1. The PCH `.gch` files existed, the failure repeated with `make -j1`, and removing only the earlier forced top-header include let a failing translation unit compile. This establishes a build-strategy compatibility issue, not a dependence on test order or the latest architecture refactors. It does not identify the first affected repository/toolchain revision.

On Linux, the fixed `simple_mnist` and `mnist` model tests both passed exact reference comparison independently and in consecutive runs using the same model-test directory. The tiny regression also passed with Clang 22.1.8 using matching compiler settings. A separate original split translation unit compiled with matched Clang PCH settings, which shows the reported GCC missing-header failure is compiler-sensitive. The simulator regression and the same model-verification workflow have also been validated on macOS with Verilator 5.044.

Additional Linux validation used one existing vector per model/node: all 6 `simple_mnist` node cases and all 15 `mnist` node cases passed exact comparison. The `operators.ConvTest`, `operators.MaxPoolTest`, and `operators.SoftmaxTest` suites passed all 25 cases. Only those two models had extracted artifacts available; no training or reference regeneration was needed.

