# P=8: eight scalar banks versus four true dual-port banks

Measured on 2026-10-20 with `simple_mnist_int8`, Vivado 2026.1,
`xc7a200tfbv484-2`, default out-of-context synthesis of `ModelTop`, and a 10 ns
core clock. Requantization/Softmax fractional precision is 32/24 bits in both.
Each ping-pong buffer stores 6,272 eight-bit elements. Transaction depth is four.

| Metric | Scalar banks | True dual-port banks |
| --- | ---: | ---: |
| Arrays per buffer | 8 | 4 |
| Arrays across both buffers | 16 | 8 |
| Rows per array | 784 | 1,568 |
| Activation RAMB18E1 primitives | 16 | 8 |
| Activation BRAM, 36 Kb equivalents | 8 | 4 |
| Whole-model RAMB36E1 primitives | 12 | 12 |
| Whole-model RAMB18E1 primitives | 32 | 24 |
| Whole-model BRAM, 36 Kb equivalents | 28 | 24 |
| LUTs | 11,611 | 8,415 |
| Registers | 4,370 | 4,177 |
| Setup WNS | +1.974 ns | +1.974 ns |
| Hold WHS | +0.162 ns | +0.162 ns |
| Saved-vector inference cycles | 28,169 | 28,169 |

Dual-port banking reduces activation BRAM by 50%, whole-model BRAM by 14.3%,
and LUTs by 27.5%. Both 784-by-8 scalar banks and 1,568-by-8 dual-port banks
fit one RAMB18E1 each, so fewer arrays improve packing at P=8. The buffers
retain separate source/destination ownership; no tensor is copied per lane.

Overall slack and saved-vector cycles are unchanged. Both worst setup paths
start at `stage_0/dispatcher/queues_0/enq_ptr_value_reg[0]` and end at
`stage_0/lane_1/conv/mac/accumulator_reg/CEA2`. The data delay is 7.542 ns with
nine LUT levels, including 6.091 ns of estimated routing delay.

The experimental layout selects a bank using address modulo P/2. Lanes 0–3
use port A and lanes 4–7 use port B; each port arbitrates its lane group
oldest-first and broadcasts duplicate addresses within that group. The directed
eight-address same-bank test needs eight physical issue cycles with scalar
banks and four with dual-port banks. Contiguous eight-lane reads issue in one
cycle in both layouts. Enable the option with `-Dnn2hl.dualPortActivation=true`.

Verification completed:

- Production Scala compilation and both P=8 RTL elaborations passed.
- Emitted RTL contains exactly 16 scalar bank instances or eight dual-port bank
  instances across the two buffers. Vivado recognized all eight dual-port arrays
  as true dual-port RAM templates.
- All 18 selected native memory checks passed: P=8 scalar/dual-port, P=2 dual-port
  regressions, ordering, masks/padding, backpressure, commit accounting, ownership,
  reset/restart, capacity one, structural counts and invalid-request assertions.
- Four dual-port P=8 executor scenarios passed, covering pooling, stalls and
  repeated execution.
- Six strict saved-model comparisons passed: P=8 scalar/dual-port, default execution
  at P=1/2/4, and dual-port P=2. All use the unchanged, provenance-validated
  integer reference vector 000. P=8 full-model stall/reset stress was not added;
  P=8 memory and executor tests provide those narrower protocol checks.

See `memory-native.log`, `model-validation.log`, `experiment.json`, `results.json`
and `bram.csv`. Each layout retains its RTL identities, matching production source
hashes, synthesis console log, synthesis checkpoint and reports under `vivado/ooc/`.
`inspect.tcl` independently reopened both checkpoints and wrote hierarchical
utilization, primitive names and ten setup paths per design. Inspection completed
successfully without error diagnostics.

The initial interpreted memory run was intentionally stopped because it was slow;
the selected checks were rerun successfully with Verilator. Its partial log is
retained in `generate-and-memory.log`. Expected assertion diagnostics in the
invalid-request cases are passing tests. The scalar-bank Vivado launch logged a
startup `Failed to create directory 'C'` diagnostic; the synthesis Tcl still
completed with status zero, and its checkpoint was independently reopened.

These are synthesis estimates, not routed timing or physical-board validation.
The OOC flow has no input/output delays or placed clock-source constraint.
Checkpoint timing inspection reports the corresponding `HD.CLK_SRC` warning;
the table uses the original matched synthesis timing summaries. No clock, reset,
pin or CDC constraints were changed, and no board was programmed.
