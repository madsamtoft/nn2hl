# Convolution parameter reset-gating candidate

`ConvParameterDelivery` now calculates request winners and broadcast candidates
without the common reset qualifier. Actual lane grants and ROM reads are gated
at acceptance. Arbiter output ready is low during reset, preserving the old
round-robin history behavior; raw broadcast candidates use chosen/valid rather
than fire, so that ready/reset does not return to the selection network.
Verification wait counts remain zero during reset. No pipeline stage is added.

Production changes: `src/main/scala/generator/ConvParameterBanks.scala`.
Test changes: `src/test/scala/generator/ParallelConvSpec.scala` extends the existing
P=2/4/8 feeder stress cases with valid requests/output readiness held high during
reset and checks that input acceptance and weight/bias reads remain disabled.
Original source line endings and other working-tree changes are preserved.

Evidence:

- `baseline/feeder-unsandboxed.log`: three original feeder stress tests pass.
- `candidate/focused.log`: production `compile` and nine focused tests pass
  (three feeder tests and six delayed-response/backpressure/reset-cancellation cases).
- `candidate/comparison.json`: six before/after feeder traces, two runs at each
  P=2/4/8, match exactly in accepted/output events, traffic counters and cycles.
  Cycle counts are 533, 358 and 198 for this synthetic feeder workload, respectively.
- `candidate/reference-preflight.json`: existing integer simple_mnist_int8 reference
  is provenance-validated with unchanged schema-v2 manifest, precision 32/24,
  saved vector 000 and seed 42. No references were generated or replaced.
- `candidate/saved-models.log`: saved-model checks at P=1/2/4 with scalar banks and
  P=8 with dual-port activation memory. All four checks passed.
- `candidate/change.patch`: focused diff against the captured pre-change files.

Host checks use sbt 1.12.15, Java 17 and Verilator 5.044. sbt was invoked through
its existing launcher jar and required access outside the sandbox for its boot
lock/cache. The first sandboxed launch failed before running tests. Existing
CRLF line endings cause ordinary `git diff --check` warnings across whole files;
`git -c core.whitespace=cr-at-eol diff --check` passes for the changed files.

Emitted P=2 simulation RTL was inspected: request and arbiter candidate valid
expressions exclude reset; final grants and arbiter service/ROM enables include
reset. This is elaboration evidence, not a synthesized/routed timing result.

No synthesis, placement, routing, constraint modification or board programming
was run for this candidate. The +0.111 ns original routed design is unchanged;
a matched candidate implementation is required before claiming a WNS gain or
ruling out a different new critical path. Saved-model comparisons use available
simple_mnist_int8 references, not a newly generated reference for mnist_int8.
