# Mini toolchain cleanup validation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Validation on 2026-10-18 used the existing working tree, saved MNIST artifacts,
Python 3 with pyserial, Chisel 3.6.1 and Verilator. No physical UART device was
opened, no new vendor implementation was run and no FPGA was programmed.

| Check | Result |
| --- | --- |
| `python3 -B -m ci.run_python` | 116 tests across all 11 modules passed |
| Final focused `test_fpga_verify.py` run after programming-record bookkeeping | 24 tests passed |
| `sbt -Dsimulator=verilator "testOnly fpga.UartSpec fpga.TensorUartBridgeSpec"` | 14 tests, two suites passed; P=1/2/4 bridge cases included |
| Mini P=4 RTL elaboration for saved `mnist_int8` | Passed; emitted PLL wrapper and frequency metadata |
| `scripts.fpga_identity` on that emitted RTL | Passed |
| Production `build::run` receipt writer with stubbed Vivado commands | Passed under Tcl 9.0.3; records Mini model/P/top/clocks/XDC/CDC script |
| Public build/program Make dry runs | Mini top selected; reuse-build programming performs no elaboration/build |
| Public Make verification with an intentionally missing model | Nonzero exit, complete failure report, no serial access |
| Read-only saved MNIST reference preflight | Strict provenance passed; one 784-input/10-output vector |
| `git diff --check` | Passed |

The full Python suite covers strict manifest identity, pairing/shapes, exact
signed comparisons, mismatches, empty/partial/extra UART responses, CH340
selection, subprocess failures/timeouts, stage ordering, sweep continuation,
recovery success/failure/budget exhaustion, unexpected exceptions, checkpoints,
interruption, existing report-directory refusal and stale/modified build identity.
Production UART protocol tests remain in `test_fpga_diagnostics.py` and the two
Scala suites. Heartpacket/echo-specific tests and their retired dependencies were
removed from discovery.

Logs, emitted RTL/identity, Make dry runs and the missing-model failure report
are retained locally under `build/fpga-toolchain-check/`. The first Scala attempt
was blocked by sandbox access to sbt's home-directory lock; the same focused
command passed with cache access. This is not a Scala failure.

These checks validate the infrastructure and preserved simulated protocol.
The new orchestration still needs its first actual Vivado build and physical
smoke verification. The receipt writer was exercised with stubbed commands, not
a new Vivado process; routed acceptance parsing was checked against fixtures and
the existing 2026.1 Mini report format. Use the [small smoke procedure](../fpga.md#smoke-test-and-limits)
before explicitly requesting an unattended multi-model programming campaign.
