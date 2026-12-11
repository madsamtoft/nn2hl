# Historical evidence archive

These records preserve measured results, artifact identities, rejected candidates
and investigation scope. **They are not current operation instructions.**
Commands may target removed code, retired board profiles or older constraints;
recorded recommendations are not current development tasks. Use the
[current guides](../README.md) for supported workflows and
[FPGA validation status](../fpga.md#physical-validation-status) for what has and
has not been physically demonstrated.

Historical source names and local output paths are retained as identifiers.
Unavailable local links are written as plain paths, not broken hyperlinks.
Most `build/`, `generated/`, `artifacts/`, `test_run_dir/` and `vivado/build/`
evidence is ignored by Git and is not guaranteed to exist in a fresh checkout.
A surviving document does not establish that its raw logs or bitstream can be
retrieved. Preserve/export those datasets separately before deleting a checkout.

## Architecture and numerical records

| Record | Retained information |
| --- | --- |
| [Architecture audit](architecture-audit.md) | Before/after source boundaries, RTL/cycle comparisons, baseline failures |
| [Banked activation memory](banked-activation-memory.md) | Reservation/commit contracts and original resource/timing evidence |
| [Scalar parameter delivery](scalar-parameter-delivery.md) | Scalar/lane boundary review and functional results |
| [Operator chaining](operator-chaining.md) | Matched cycle/traffic/area/timing comparisons |
| [Tensor views](tensor-views.md) | Layout/compaction acceptance and measured boundary removal |
| [Parallel scalar execution](parallel-scalar-execution.md) | Integration milestones, lane/fallback checks and benchmarks |
| [Parallel Linear](parallel-linear.md) | Parameter partitions, workloads and routed measurements |
| [Parallel Conv](parallel-conv.md) | Window assignment, delivery arbitration and routed measurements |
| [Shared control](parallel-shared-control.md) | Retained/rejected control changes and matching results |
| [Scaling analysis](parallel-scaling-analysis.md) | P=1/2/4 evaluation and projections distinguished from measurements |
| [P=8 validation](parallel-p8-validation.md) | Exact functional results and failed routed 100 MHz timing |
| [P=8 timing](parallel-p8-timing.md) | Candidate snapshots, WNS/TNS/resource comparisons; deferred scope |
| [Requantize review](requantize-review.md) | State/rounding/latency contract and cleanup checks |
| [Parameter addressing](parameter-addressing.md) | Original arithmetic paths, address invariants and measured optimization |
| [Pooling address optimization](pooling-address-optimization-2026-10-15.md) | Recurrence change and matched functional/timing evidence |
| [Linear/MAC investigation](linear-mac-investigation-2026-10-15.md) | Baseline identities and critical-path diagnosis |
| [Linear/FC1 optimization](linear-fc1-optimization-2026-10-15.md) | Candidate comparisons, DSP mapping and cycle-preservation evidence |
| [Timing closure](timing-closure-2026-10-15.md) | Earlier device/constraint family and retained experimental results |
| [MNIST numerical validation](mnist-numerical-validation.md) | Q/DQ extraction fix, ONNX oracle policy and retained bias/Softmax differences |

## Test and tooling investigations

| Record | Retained information |
| --- | --- |
| [Complete-model robustness](functional-robustness.md) | Original deterministic schedules, seeds and coverage matrix |
| [Python reliability](python-test-investigation.md) | Failures, synthetic training/export scope and recorded repairs |
| [Scala resource investigation](scala-test-investigation.md) | Thread/context exhaustion and before/after resource measurements |
| [Simulator compatibility](simulator-compatibility-validation.md) | PCH/compiler/revision observations from the former testing guide |
| [Reference validation](reference-provenance.md) | Original strict/legacy checks and byte-identical CI regeneration evidence |
| [Reference migration](reference-provenance-migration.md) | Artifact/cohort inventory, independent numerical checks and missing identities |
| [Initial CI validation](ci-initial-validation.md) | Original local counts/fixture cycles; no hosted-run claim |
| [Development roadmap](development-roadmap-2026-10-17.md) | Superseded priorities, completed milestones and numerical baselines |

## Board and physical investigations

| Record | Retained information |
| --- | --- |
| [UART numerical investigation](fpga-numerical-debug.md) | Historical failures, raw captures, ROM/RTL comparisons and board-identification chronology |
| [Early heartpacket investigation](fpga-uart-heartpacket.md) | Incorrect-board operational context and unsuccessful serial experiments |
| [Native Mini heartpacket](fpga-uart-heartpacket-mini.md) | Correct Mini identification/pins and native TX measurement |
| [PLL Mini heartpacket](fpga-uart-heartpacket-mini-pll.md) | Native bitstream SHA256 and isolated 50→100 MHz experiment scope |
| [Earlier Pro clocking validation](fpga-clocking-history.md) | Historical part/profile, timing/resource numbers and bitstream hash |
| [CDC/UART audit](cdc-uart-audit.md) | Exact reset/RX exceptions, matched route evidence and scoped CDC-1 finding |
| [Toolchain cleanup validation](fpga-toolchain-validation.md) | Software/mock checks of consolidated automation; physical end-to-end still pending |

## Physical capture index

The following original local directories retain `tx.bin`, `rx.bin`,
`events.jsonl` and `summary.json`. Recorded model identity comes from host artifact
hashes, not FPGA readback. Counts are 784 TX and 10 RX bytes in each capture.

| Capture directory | Recorded model | Recorded result |
| --- | --- | --- |
| `build/physical-test-20261018-154404/` | simple_mnist_int8 | match |
| `build/physical-test-20261018-155336/` | mnist_int8 | mismatch |
| `build/physical-test-20261018-155540/` | mnist_int8 | match |
| `build/physical-test-20261018-160653/` | mnist_int8 | match |
| `build/physical-test-20261018-161858/` | mnist_int8 | match |

The four matches record no stale/early bytes. The last two bind the same model,
input and expected hashes (prefixes `602c8f7d`, `ed16aff6`, `706dce6d`); earlier
MNIST captures bind a different cohort. Their event files do not identify P or
bitstream SHA256, so the capture alone cannot establish the programmed
configuration. No new cause is inferred for the earlier mismatch.

The retained Mini P=4 routed report separately identifies `ShengtengMiniTop`,
Vivado 2026.1 and `xc7a200tfbv484-2`, with setup WNS +0.866 ns and hold WHS
+0.048 ns. Native heartpacket recorded six exact patterns in 6.0013 seconds and
mean host-observed interval 0.999990 s. These are historical observations, not
new timing/electrical measurements or tests of the consolidated automation.
