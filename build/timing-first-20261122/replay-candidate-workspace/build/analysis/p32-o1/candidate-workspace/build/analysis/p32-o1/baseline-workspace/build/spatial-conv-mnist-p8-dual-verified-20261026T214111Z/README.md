# P=8 MNIST: spatial versus channel convolution

Both modes were generated from the same 68 source hashes, with identical model and parameter hashes, precision, P=8 and dual-port activation memory. The only intended configuration difference is `CONV_SCHEDULE=channel` versus `spatial`. The default remains channel.

## Physical build

Vivado 2026.1, `ShengtengMiniTop`, Mini `xc7a200tfbv484-2`, 50 MHz input and PLL-generated 100 MHz network clock. Both runs use production `artix7_200t_mini.xdc` and `clocking/async_io.tcl`, six threads, physical optimization and timing rejection enabled. No clock, reset, pin or CDC constraints were changed.

Both runs completed. Channel passed the routed timing gate and generated an accepted bitstream; spatial was rejected by that unchanged gate.

| Routed metric | Channel | Spatial |
|---|---:|---:|
| WNS at 100 MHz | +0.789 ns | -9.071 ns |
| TNS | 0 ns | -15,427.426 ns |
| Failing setup endpoints | 0 | 8,061 |
| Hold slack | +0.062 ns | +0.060 ns |
| Failing hold endpoints | 0 | 0 |
| Pulse-width slack | +3.870 ns | +3.870 ns |
| Failing pulse-width endpoints | 0 | 0 |
| LUTs | 14,764 | 23,128 |
| LUT logic / LUT memory | 12,566 / 2,198 | 20,718 / 2,410 |
| Registers | 9,496 | 9,749 |
| BRAM tiles | 144.5 | 130.5 |
| DSPs | 152 | 152 |
| Accepted bitstream | Yes | No: failed timing |

Spatial adds 8,364 LUTs (+56.7%) and 253 registers (+2.7%), saves 14 BRAM tiles (-9.7%), and uses the same DSP count. Routed report utilization is 11.03% versus 17.29% LUTs, 3.55% versus 3.64% registers, and 39.59% versus 35.75% BRAM. Both have zero routing errors. These are routed-to-routed measurements, not synthesis estimates.

Channel artifacts: [bitstream](../channel-conv-mnist-p8-dual-verified-20261027T093240Z/vivado/board/nn_mnist_channel_p8_dual.bit), [accepted receipt](../channel-conv-mnist-p8-dual-verified-20261027T093240Z/vivado/board/build-receipt.txt), [timing](../channel-conv-mnist-p8-dual-verified-20261027T093240Z/vivado/board/reports/route_timing.rpt), [resources](../channel-conv-mnist-p8-dual-verified-20261027T093240Z/vivado/board/reports/route_utilization.rpt).

Spatial artifacts: [timing](vivado/board/reports/route_timing.rpt), [resources](vivado/board/reports/route_utilization.rpt), [failed routed checkpoint](vivado/board/project/nn_mnist_spatial_p8_dual.runs/impl_1/ShengtengMiniTop_routed_error.dcp). No spatial bitstream was produced. Channel receipt/bitstream/RTL hashes and both modes' source/initialization hashes were checked at completion.


The spatial worst setup path starts at `stage_0/stage/windows/position_reg[4]/C` and ends at `windows/kx_reg[1]_rep/D`. Data-path delay is 18.866 ns: 5.194 ns logic plus 13.672 ns routing, with 27 logic levels. Coordinate calculation, row/cache selection and bank grants feed vector completion and tap traversal control within one cycle. A future timing fix should register coordinates/read requests and break this grant-to-traversal feedback, then repeat functional and physical checks.

Both board reports must be assessed beyond setup/hold alone. Spatial has no unclocked or unconstrained internal endpoints; the board reports list two inputs and one output without ordinary delay constraints. The preserved external UART RX CDC-1 Critical and synchronized-reset CDC-9 Info findings are not full CDC signoff. See routed DRC/methodology and timing/clock/exception reports in each run. Spatial methodology includes large setup violations, RAM output-register warnings and the existing reset-LUT warning.

## Exact full-model simulation

The native Verilator 5.044 harness runs each mode's exact saved board RTL with `ModelTop` as the top, bypassing PLL/UART. It uses existing `mnist_int8` input/output 000, always-ready output, checks all ten output values, lane masks, final marker and absence of trailing output. Both modes pass two consecutive inferences. The strict reference provenance preflight passes: 16 expanded nodes and 44 hashed files, no missing guarantees.

Cycles are measured from the first offered input through the final accepted output, inclusive. Reset, UART and host overhead are excluded; input load and output acceptance are included. These are simulation cycles, not measured board latency.

| Metric | Channel | Spatial |
|---|---:|---:|
| First inference cycles | 536,887 | 546,097 |
| Input load cycles | 98 | 98 |
| Cycles after input load | 536,789 | 545,999 |
| Second inference cycles | 536,889 | 546,099 |
| Exact reference matches | 2/2 | 2/2 |

Spatial takes 9,210 additional cycles, or 1.7154% more for this full MNIST model. Its convolution channel counts already fill channel-mode lane groups, while spatial introduces a partial spatial batch in the smaller output plane. These measurements use current-source RTL for both schedules, replacing the earlier archived-channel comparison.

## Isolated convolution examples

Fixtures have one input channel, 28x28 input, 3x3 kernel, stride 1, no padding and 26x26 output, using real dual-port tensor memory and exact golden outputs. Stage cycles exclude tensor loading/draining; total cycles include both. These fixtures differ from full MNIST.

| P | Output channels | Channel stage cycles | Spatial stage cycles | Stage speedup | Channel total | Spatial total |
|---:|---:|---:|---:|---:|---:|---:|
| 8 | 1 | 6,120 | 801 | 7.64x | 6,310 | 991 |
| 8 | 18 | 18,289 | 13,806 | 1.32x | 19,915 | 15,432 |
| 16 | 1 | 6,114 | 417 | 14.66x | 6,213 | 516 |
| 16 | 18 | 12,199 | 6,996 | 1.74x | 13,021 | 7,818 |

P=16 is simulation/structural evidence only. Single-channel unused MACs can be synthesis-pruned; these stage speedups do not establish equal-resource board speedups. All examples retain identical MAC counts, source reads and destination writes between schedules. The machine-readable report records shared weight reads and broadcasts.

## What changed

- `BufferedConvControl`: optional P adjacent flattened output positions in one channel, spanning output rows, with lane masks, row prefetch and partial-read assembly. Channel traversal is retained.
- `ConvWindowStorage`: shared banked row cache with synchronous replies, identical-word multicast and arbitration/retry for conflicting words. No per-reader cache replication. Spatial cache capacity includes the vertical span of a batch plus a spare row; arbitrary stride/bank conflicts can still require retry clocks.
- `BufferedConvStage`: existing exact scalar Conv cores consume distinct spatial inputs and one shared weight/bias ROM. Per-lane address/count/final handling preserves partial batches and final write acceptance.
- `BankedExecutionStage`, Make/config, sbt and FPGA elaboration stamps: select and track `CONV_SCHEDULE`; default `channel`. Changing the mode invalidates cached RTL.
- Added numerical, cache-conflict, delayed-response, backpressure, reset, final-row completion, parameter-sharing and paired cycle tests. Arithmetic operators, tensor-buffer ownership and board constraints were preserved.

## Verification and limits

- Broad Scala regression: 78 tests across ParallelConvSpec, ParameterAddressSpec and TensorMemoryTest passed before the final prefetch corrections.
- Final-source focused regression: 10 passed, including stride-2 numerical cases, bank conflicts, final-row fence and P=8 paired benchmarks.
- Final-source P=16 comparisons: 2 passed.
- Strict saved simple-MNIST checks at P=1,2,4 passed one vector each.
- Makefile tests: 27 passed; FPGA project/identity tests: 10 passed.
- Full Python suite: 175 cases, 6 failures and 1 import error. Existing CRLF Docker shell wrapper breaks six subcases; `test_ci` lacks PyYAML. No dependencies were installed or references regenerated to conceal failures.
- Native board-RTL simulation does not enable all internal Chisel assertions; focused Scala verification covers internal protocol checks.

Complete source/model/RTL/reference hashes, cycle records, physical metrics, paths and validation outcomes are in [comparison.json](comparison.json). Completed test logs are under `validation/`. Each RTL directory preserves `identity.json` and `elaboration.json`.

## Reproduce

Run from the repository root, assigning a fresh output directory for each mode:

```sh
make fpga-build MODEL=mnist PARALLELISM=8 DUALPORT=true CONV_SCHEDULE=spatial FPGA_RTL_DIR=<spatial-dir>/rtl/ FPGA_BUILD_ROOT=<spatial-dir>/vivado FPGA_PROJECT=nn_mnist_spatial_p8_dual FPGA_THREADS=6
make fpga-build MODEL=mnist PARALLELISM=8 DUALPORT=true CONV_SCHEDULE=channel FPGA_RTL_DIR=<channel-dir>/rtl/ FPGA_BUILD_ROOT=<channel-dir>/vivado FPGA_PROJECT=nn_mnist_channel_p8_dual FPGA_THREADS=6
```

The exact harness is `sim/cycle_bench.cpp`; the channel directory contains an identical copy. Raw output records and build logs are retained in the separate run directories. No device programming is part of these measurements.
