# P=2 activation BRAM comparison

Measured on 2026-10-20 using `simple_mnist_int8`, Vivado 2026.1,
`xc7a200tfbv484-2`, and a 10 ns core clock. Both runs synthesized `ModelTop`
out of context with default synthesis settings. Requantization precision was
32 fractional bits and Softmax precision was 24. Activation capacity is 6,272
eight-bit elements per buffer, with four transaction slots.

| Layout | Activation RAMB36E1 | Whole-model RAMB36E1 | Whole-model RAMB18E1 | Whole-model 36 Kb tiles |
| --- | ---: | ---: | ---: | ---: |
| Two scalar banks per buffer | 4 | 18 | 6 | 21 |
| One true dual-port array per buffer | 4 | 18 | 6 | 21 |

The dual-port layout saves no BRAM for this tensor size. The baseline has four
3,136-by-8 banks, each mapped to one RAMB36E1. The dual-port layout has two
6,272-by-8 arrays, each mapped to two RAMB36E1 primitives. No tensor is replicated
per lane. Enable the option with `-Dnn2hl.dualPortActivation=true` at elaboration.

`bram.csv` was extracted from independently reopened synthesis checkpoints.
Each layout retains its RTL, model/parameter/RTL identities, source hashes,
checkpoint, synthesis logs, utilization/timing reports, hierarchical utilization,
and primitive names under its own directory. The two recorded production source
identities match. Subsequent production edits only clarify comments.

Validation completed:

- Production Scala compilation passed.
- All 14 selected P=2 memory checks passed, covering both layouts, FIFO delivery,
  stalls, masks/padding, write commits, buffer ownership, reset/restart, capacity
  one, structural storage, and same-bank issue cycles.
- Seven baseline executor checks passed; one failed because
  `src/test/resources/models/channel_address_int8/model.json` is absent.
- Four dual-port executor scenarios passed, with/without pooling and stalls.
- Both saved-model tests passed for baseline P=1/2/4 and dual-port P=2, using
  the existing provenance-validated integer vector 000. These include repeated
  inference, deterministic stalls, final-beat backpressure and reset.

See `memory-and-executor.log` and `model-validation.log` for test evidence.
The expected assertion failures in the invalid-request tests are passing tests.

Both synthesis Tcl runs completed and wrote checkpoints/reports. Make's final
message collector lacked execute permission; diagnostics were subsequently
collected by invoking the existing script through Bash without changing sources.
The dual-port launch also logged a startup `Could not open 'C' for writing`
diagnostic. Independent checkpoint reopening and resource extraction completed
without errors; see `inspect.log`. These are synthesis measurements, with no
routed timing or physical-board validation claimed.
