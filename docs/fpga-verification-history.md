# Physical verification history

These are historical observations, retained separately from the current
[Mini workflow](fpga.md). No historical capture was rewritten or deleted by the
cleanup. Completed heartbeat/echo implementations and their dedicated commands
are retired; their documents preserve the original experiment procedures.

- [Native Mini heartbeat](fpga-uart-heartbeat-mini.md): six exact patterns in
  five seconds on 2026-10-18; the original document identifies its report path.
- [Mini PLL heartbeat](fpga-uart-heartbeat-mini-pll.md): original clocking experiment.
- [Mini echo](fpga-uart-echo-mini.md): original RX/TX isolation procedure.
- [UART numerical investigation](fpga-numerical-debug.md): chronology, hypotheses,
  superseded scripts and evidence, including failed experiments.
- [Pro clocking validation](fpga-clocking-history.md) and [CDC audit](cdc-uart-audit.md):
  historical reports and clock/reset assumptions; Pro is no longer a target.

The repository currently retains these host captures in ignored `build/` storage:

| Capture directory | Recorded model | Recorded result | TX / RX bytes |
| --- | --- | --- | --- |
| `build/physical-test-20261018-154404/` | simple_mnist_int8 | match | 784 / 10 |
| `build/physical-test-20261018-155336/` | mnist_int8 | mismatch | 784 / 10 |
| `build/physical-test-20261018-155540/` | mnist_int8 | match | 784 / 10 |
| `build/physical-test-20261018-160653/` | mnist_int8 | match | 784 / 10 |
| `build/physical-test-20261018-161858/` | mnist_int8 | match | 784 / 10 |

Each directory contains `tx.bin`, `rx.bin`, `events.jsonl` and `summary.json`.
The four matches record no stale/early data. The failed MNIST capture is retained
alongside its later match; no new cause is inferred here. The last two matching
captures bind the same model/reference hashes (`model_sha256` beginning
`602c8f7d`, input `ed16aff6`, expected output `706dce6d`). Earlier MNIST captures
bind a different model/reference cohort. Their event files identify artifacts
and UART settings but do not include a bitstream hash or parallelism, so those
properties cannot be reconstructed from the UART capture alone.

The user has verified Mini simple_mnist P=1 and mnist P=1/P=4. The saved Mini P=4
routed timing report independently identifies `ShengtengMiniTop`, Vivado 2026.1,
`xc7a200tfbv484-2`, setup WNS +0.866 ns and hold WHS +0.048 ns. These are
historical results, not tests of the newly refactored orchestration. Some report
paths cited in the older documents are absent from this checkout; the documents
remain evidence of their original scope, not claims of newly repeated tests.

Historical `build/` evidence is local and ignored by Git. Archive it separately
if it needs to survive checkout deletion or movement. New verification campaigns
use unique report directories and record the build/program/UART identities
together rather than inferring a programmed configuration from serial output.
