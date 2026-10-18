# Scalar parameter delivery preparation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Conv and Linear now expose scalar weight/bias responses without owning parameter
ROMs or global output traversal. Model execution remains P=1, batch size 1 and a
single tensor chain. No activation banking, arbitration, vector arithmetic,
quantization change or stage-scheduling change is included.

## Contracts and ownership

`generator/LaneWork.scala` contains elaboration/reference descriptions, not new
hardware controllers:

- `LaneWork` identifies a strided assignment of complete output reductions.
- `LaneOutput` associates logical output identity, physical destination and the
  assignment's final result. Keep these tags outside scalar arithmetic in an
  ordered queue when lanes are implemented.
- `LaneOutstanding` counts accepted activation/parameter transactions not yet
  delivered or canceled.
- `LaneCompletion` distinguishes output enqueue from physical RAM commit. The
  stage barrier requires all expected commits, drained chains and no outstanding
  transactions, including empty assignments.

`operators.Conv(taps)` and `operators.Linear(inFeatures)` retain their scalar
activation/output streams. Their `parameters: ScalarParameterResponse` contains
signed INT8 weight and INT32 bias inputs. For an operand accepted at edge t,
deliver the matching parameter response in the following cycle. Bias is required
only for a first operand. A future feeder with variable access latency must
buffer/reserve the response before dispatching the operand; arbitrary latency is
not permitted inside this response boundary.

Conv retains its operands, parameter-hold, group-bias and result state and the
unchanged MAC. Linear retains its operand, weight, bias, MAC-pending and FSM
registers. `LinearParameterProgress` exports the existing consume event, local
feature position and stored lane-final flag. It adds no register or global
output identity. In particular, the non-power-of-two parameter address advances
on the original consume clock rather than moving onto the ROM-enable cone.

`generator/ParameterFeeders.scala` implements the production P=1 compatibility
adapters `StoredConv` and `StoredLinear`. They own the original ROMs, enables,
parameter-address registers and global channel/neuron traversal. Each adapter
contains one scalar core and one weight/bias ROM pair, with no new buffering.
`NodeBuilder` and existing stored-operator harnesses use these adapters. Future
P-lane stages must instantiate the scalar cores and share external parameter
storage rather than instantiate P complete compatibility adapters.

The scalar `last` flag denotes the final assigned reduction. The compatibility
adapters retain the original whole-tensor sequence. Global output identity and
destination addresses do not enter the arithmetic cores.

## Verification evidence

Evidence is saved under `build/scalar-parameters/`, with original source/RTL,
candidate RTL, identity manifests, logs, JUnit reports, UART harness/binaries and
separate routed checkpoints/reports. The original source revision is
`59ae4143fe22199a0f03533dc47244f45f238964`.

The original parameter/address suite passed before editing. All 26 full
cycle/address/output trace fingerprints match the refactor, including boundary
stalls and repeated reset/restart cases. The 22 distinct fingerprints, keyed by
geometry, stalls and parameter identity, are retained in
`src/test/resources/parameter-address-traces.txt` and checked by the existing
`operators.ParameterAddressSpec` suite. That suite also checks enabled one-cycle
ROM responses and output retention when reads are disabled.

Four additional standalone-core cases cover Conv/Linear with one/three taps,
arbitrary nonsequential work identities, signed extremes and INT32 wrapping,
one-cycle parameter responses followed by poisoned values, input/output stalls,
restart and reset during pending arithmetic. They contain no parameter ROMs.
The planner suite checks assignments for P=1/2/4, empty lanes, non-divisible output
counts and the enqueue/commit/transaction completion barrier; these are contract
checks, not P>1 hardware execution.

The affected 16-suite integration run passed 69 tests. It includes Conv, Linear,
parameter addressing, MAC, planner, memory/traversal, stored/shared Conv,
operator chaining, views, quantization transitions and reset/restart. The six
existing simple-MNIST node cases and complete model passed exact integer
comparisons with unchanged saved vectors and identical cycles:

| Boundary | Original | Refactored |
| --- | ---: | ---: |
| Conv | 54,871 | 54,871 |
| ReLU | 5,409 | 5,409 |
| Conv Requantize | 5,411 | 5,411 |
| Flatten | 5,409 | 5,409 |
| Linear | 113,603 | 113,603 |
| Linear Requantize | 13 | 13 |
| Complete simple-MNIST model | 157,659 | 157,659 |

Model cycles use the existing setup/input/compute/output test boundary. The
saved production FPGA RTL for both versions passed two UART transactions without
reset, with ten exact output bytes, 868 clocks/bit and no bridge fault. Each
transaction took 7,049,583 clocks with one idle clock between input frames and a
one-bit final guard. This is simulation of saved FPGA RTL, not a board test.

The existing simple-MNIST model/parameter hashes match its reference manifest;
the saved unseeded input vector is reused. No training, extraction or reference
regeneration was performed. Missing generated planner fixtures were restored
from the existing cached CI fixtures without modifying production artifacts.

Both saved simple-MNIST FPGA implementations were synthesized and routed using
Vivado 2026.1 SW build 6511674, `xc7a200tfbv484-1`, six threads, normal synthesis,
`opt_design`, `place_design`, `phys_opt_design` and `route_design`. The board XDC,
10 ns clock, 100 MHz/115200 baud generation and precision 32/24 are unchanged;
verification instrumentation is disabled in both saved FPGA designs. No
bitstream generation or programming was performed.

| Routed simple-MNIST metric | Original | Refactored |
| --- | ---: | ---: |
| LUTs | 616 | 598 |
| FFs | 542 | 542 |
| BRAM tiles / DSPs | 21.5 / 8 | 21.5 / 8 |
| Setup WNS / TNS (ns) | +1.576 / 0 | +1.446 / 0 |
| Hold WHS / THS (ns) | +0.082 / 0 | +0.069 / 0 |
| Pulse-width slack (ns) | +4.500 | +4.500 |
| Setup / hold / pulse failing endpoints | 0 / 0 / 0 | 0 / 0 / 0 |

The refactor retains constrained internal 100 MHz closure, with 18 fewer mapped
LUTs and 0.130 ns less setup margin in this model. These are measured mapping and
routing differences, not an arithmetic or throughput improvement. FF, BRAM and
DSP counts are unchanged. All 1,624 candidate routable nets are fully routed with
zero errors; there are no unclocked registers, unconstrained internal endpoints,
combinational loops or reported CDC paths.

The original worst path was Conv weight BRAM to MAC/DSP input (4.636 ns data
delay, one LUT level). The candidate worst path is executor `state_reg[2]` to
Conv bias-ROM `ENBWREN`: 7.870 ns data delay, 1.969 ns logic, 5.901 ns routing,
seven LUT levels. It follows stage/read validity and scalar input acceptance into
the unchanged bias-enable condition. The different endpoints and setup/skew
requirements prevent directly comparing their data delays as an arithmetic
regression. No new arithmetic registers or timing exceptions were introduced.

Both routes retain the same methodology/DRC warning counts for RAM output
registers/collisions, DSP pipelining, board configuration voltage and missing
RESET/UART input/output delays. This does not establish external I/O timing or
physical board operation. `comparison.json`, effective XDC, critical paths,
utilization, route status, CDC and DRC reports are retained with the evidence.

## Remaining acceptance and banked-memory dependencies

At scalar-milestone validation, the requested MNIST artifacts and vectors were
absent (`artifacts/mnist_int8` and `verification/vectors/mnist_int8`), as were its
saved routed reports/checkpoints. The node/model commands stopped at the missing
model JSON. Older temporary MNIST metadata was not substituted. Therefore the
4,701,797-cycle, 1,576-LUT/1,249-FF, 131-BRAM/19-DSP, +0.560-ns MNIST baseline
was not revalidated. Full historical acceptance still requires the original
artifacts. The subsequent
[banked-memory milestone](banked-activation-memory.md) verified reproducibility
of newly available MNIST artifacts and regenerated their matching references.
Their identities differ from the historical baseline; they do not restore its
exact model or establish a comparable resource/timing result.

The banked-memory milestone supplies the standalone 2P-bank activation fabric,
tagged activation responses and commit accounting. Integration still needs
independent lane dispatch, parameter response queues, parameter
partitioning/broadcast, output-address queues, and connection of physical commit
accounting to the global lane-drain barrier. The current executor and its final
write completion remain unchanged. Softmax remains scalar; independent instances
may own complete normalization groups only.

The subsequent [parallel Linear milestone](parallel-linear.md) implements external neuron-partitioned feeders and independent Linear scalar lanes. Conv parameter parallelism remains outstanding.
