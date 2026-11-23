# Unchanged P32 MNIST manual rebuild

Phase 1 is prepared. No synthesis, implementation, bitstream generation, or
programming was launched. No production files, directives or constraints changed.
The Linear patch remains unapplied; phase 2 depends on this rebuild failing.

Run from the repository root:

```bash
python3 -B build/analysis/p32-refactor-timing/run-unchanged.py
```

The launcher prints the output path. Each invocation allocates a new directory
under `workspace/build/manual-runs/unchanged-*`, checks all copied input hashes,
and runs the existing ordinary `make -f vivado/Makefile build` flow against saved
RTL. It does not re-elaborate. Successful normal builds generate a bitstream;
there is no programming step. Keep the directory even when the timing gate fails.
Do not rerun Make directly against an existing experiment directory.

## Validated identity

The supplied investigation path was absent. The matching existing investigation
is `build/analysis/group-refactor-timing-20261115/`, copied to
`prior-investigation/`. All nine hashes in its evidence manifest match current
files, including the original failing routed-error DCP and archived O1 DCP.
Separate copies are retained as `archive/unchanged-refactor.dcp` and `archive/o1.dcp`.

HEAD is 58f773c1ac6fc8885ea3bf43248295c76b3788a0, with a clean tracked working
tree at preparation. All tracked files and the original run's 339 project inputs
were copied (1,102 files total). This includes the unchanged group refactor,
Linear, generated RTL and initialization data, Mini constraints, async_io.tcl,
Tcl build scripts and parameter artifacts. No source change was needed.
Recomputing the original content/settings signature matches
7c24fd75d5b9b32df462f1cfe6037546f5b3beb68377b233afc3b6a632b85873.
The repository's own project identity validation also passes inside the copy
with exactly this signature. Raw checks and original settings are in
`validation.json`; copied file hashes are in `input-sha256.json`.

Original effective settings are pinned explicitly by the launcher: MNIST INT8,
P32, dual-port, pipelining=1, requantize=32, softmax=24, Mini top/part,
50→100 MHz PLL, UART=115200, quantized input, normal default flow,
PHYS_OPT=1, FAIL_TIMING=1, threads/synth_threads/impl_threads=8, Vivado 2026.1.
Only output paths and workspace location differ. Actual Vivado executable/build
must be confirmed in the new log (original 2026.1 build 6511674).
Existing build Tcl and default implementation directives remain byte-identical.
The launcher's dry-run passed; no Vivado was invoked for preparation.

## Evaluation after user execution

Open the resulting routed checkpoint through Vivado MCP, including the
`ShengtengMiniTop_routed_error.dcp` in impl_1 if normal timing acceptance fails.
Compare with both archived checkpoints, saving all new reports in a separate
experiment-specific analysis directory. Record:

- Setup WNS/TNS/count, hold WHS/THS/count, pulse width, routing and coverage.
- Exact FC1 lane 17 ROM memories_3 CLKARDCLK → accumulator_reg/B[12]
  path, worst path to that endpoint, and newly exposed critical families.
- Logic/routing delay, fanout and skew; BRAM, selection LUT and DSP locations,
  DSP AREG/BREG/MREG/PREG and BRAM output-register properties.
- LUT, fabric FF, DSP, BRAM, occupied slices and control sets for all three.
- Constraint/clock/exception, DRC, methodology and CDC evidence needed to qualify
  normal timing acceptance; do not relax gates or run post-route recovery.

The retained failing refactor has setup -0.005 ns / TNS -0.005 / one endpoint,
hold +0.036 ns / THS 0. The same failing path has 2.230 ns logic and 7.245 ns
routing; O1 has 2.230 ns logic and 1.865 ns routing on the exact same pair.
O1 setup WNS is +0.092 ns. Refactor savings are 1,738 LUT and 1,049 fabric FF.
The nearby Conv2 path at +0.014 ns must also be inspected.

A fresh build may reproduce identical placement/routing: ordinary runs can be
deterministic. A single passing repetition establishes that run's closure,
not a statistical guarantee of robust margin. No timing conclusion is made
until the user executes the build and its checkpoint is inspected.
