# Implementation changes from 1946206 to 2683c0b

This report compares the committed tree at `19462060c540f59cbac0899c9d6255fa76550f50`
with `2683c0b0cde00352a8383ea97433b9c509a41c0e`, excluding the starting
commit itself. The two commits changed 39 files, with 1,668 insertions and
486 deletions. The starting revision already used 1 Mbaud UART.

The main hardware change is that the generator can now split a large memory
operation across multiple clocks while overlapping independent work. The
number of clocks depends on the generated hardware. On the recorded MNIST
workload, this kept execution within three cycles of the previous pipeline
at all three routed configurations. The main cost at higher parallelism was
more flip-flops and less setup margin.

## Configuration migration · 444e132

The dual-port switch now follows the same binary convention as pipelining.
Existing build scripts and local overrides using Boolean strings need updating.

| Interface | Previous values | Current values |
|---|---|---|
| Make and Vivado `DUALPORT` | `false` / `true` | `0` / `1` |
| Sweep environment variable `DUALPORTS` | `"true false"` | `"1 0"` |
| FPGA verification `--dualport` | `false` / `true` | `0` / `1` |
| JVM property `nn2hl.dualPortActivation` | `false` / `true` | `0` / `1` |

Both switches default to `0`. Dual-port operation still requires a power-of-two
lane count of at least two. It uses half as many activation banks as lanes and
pairs convolution parameter ROMs. The `-dual` and `-pipeline` directory suffixes
remain in use. The FPGA verification script converts the numeric option to a
Boolean when checking the saved elaboration.

For example, to generate four-lane RTL with both options enabled using existing artifacts, run

```sh
make compile-model MODEL=simple_mnist PARALLELISM=4 DUALPORT=1 PIPELINING=1
```

## Structural pipelining · 2683c0b

### How the generator chooses registers

The previous planner (v29) already selected optional register boundaries.
Each selected boundary generally contributed one clock. In v32,
[MemoryPipelining.scala](../src/main/scala/config/MemoryPipelining.scala)
describes each network by its kind, input count, group size or radix, and
number of outputs at each registered level. The planner uses lane and bank
counts, reservation slots, capacity, data width and stage geometry. It runs
during elaboration and uses structural estimates without feedback from Vivado.

For example, a 16-input priority selector with radix eight registers two
group winners, then selects the final winner in a second clock. By contrast,
two independent groups of 16 write lanes operate side by side in one clock.
This distinction lets a larger design add registers only where needed.
[PipelineNetwork.scala](../src/main/scala/memory/PipelineNetwork.scala)
implements shared selection, distribution, reduction and delay logic.
The calling modules control the final register, including when it may advance
and when pending work must be discarded.

### What changes in the datapath

| Component | Implementation change | Effect on transactions |
|---|---|---|
| [Banked reads](../src/main/scala/memory/BankedReadEngine.scala) | The first enabled lane for each distinct address represents all matching lanes. A multi-level selector advances only the winning branch. | Duplicate reads share a result. A busy bank can continue issuing successive distinct addresses without refilling the whole tree. |
| Read completion | Range initialization and classification run concurrently. Tag matching can overlap port selection. For multi-level response delivery, completion tracking starts at issue and advances alongside returning RAM data. | The schedule aligns the completion bit with data assembly. Summing all register levels would overstate read latency. |
| [Banked writes](../src/main/scala/memory/BankedWriteEngine.scala) | Per-slot priority trees select pending lanes and track whether more remain. The planner derives the refill interval from selection and command depth. | Consumption or slot reuse invalidates partial winners so stale commands cannot carry over to another packet. |
| [Stage writes](../src/main/scala/generator/StageWriteDelivery.scala) | Wide packets are divided among synchronized two-entry queues. | The queues hold two complete packets in total. Primary and skip destinations can accept independently before a packet retires. |
| [Stage control](../src/main/scala/generator/BankedModelExecutor.scala) | Registered branches distribute the stage index, execution phase and accepted launch together. | Local start, active and running signals stay aligned as distribution depth grows. |
| [Convolution windows](../src/main/scala/control/BufferedConvControl.scala) and [replay](../src/main/scala/generator/BufferedConvStage.scala) | Snapshot commands fan out to groups of up to 16 taps. Tap selection and operand broadcast can span multiple levels. | A snapshot becomes available after its final local command. Stalls hold operands and their tap, group and position together. Drain detection includes in-flight selections and broadcasts. |

The change affects scheduling and data delivery. The diff leaves scalar
operator arithmetic, training, ONNX extraction, board pins, PLL and timing
constraints unchanged. `PIPELINING=0` still bypasses the optional networks.

### Build identity and regression coverage

The generated `memory-pipeline.json` now records network shapes, read overlap,
completion alignment, write refill interval and per-stage delivery plans.
[FPGA identity validation](../scripts/fpga_identity.py) requires v32 and checks
the schedule against the recorded structures. Older plans can still appear in
[historical summaries](../logs/vivado_summarize.py), which associate each run
with its build-time elaboration. A v29 plan will fail current identity validation.

New tests exercise threshold crossings, three-level arbitration under stalls,
full-slot reuse, split RAM returns, synchronized write queues and a 288-tap
convolution snapshot. Python coverage includes numeric flags, inconsistent
pipeline metadata and reporting across versions.

## Recorded results and limits

The [committed comparison](structural-memory-pipelining.md) uses **444e132**
as its v29 baseline, after the flag migration. Both versions use
`PIPELINING=1`. The table therefore measures the planner revision with
pipelining enabled. It does not measure the effect of turning pipelining on.

| Configuration | Simulated execution cycles, v29 → v32 | Routed setup slack, v29 → v32 (ns) | LUT change | Flip-flop change |
|---|---:|---:|---:|---:|
| P4 single-port | 28,681 → 28,681 | 1.237 → 1.410 | −4 | 0 |
| P16 single-port | 17,952 → 17,955 | 0.907 → 0.600 | +3,319 | +4,884 |
| P32 dual-port | 19,304 → 19,307 | 0.669 → 0.395 | −3,427 | +10,669 |

All three v32 routes met the Mini 100 MHz timing gate with zero total negative
slack. BRAM and DSP counts were unchanged within each configuration. P16 had
the lowest execution cycle count. P32 changed both lane count and port mode,
so the difference cannot be attributed to either change alone.

The study reports 34 focused Scala tests, 265 Python tests and two saved
integer-reference vectors per configuration at P1, P2, P4, P16 and P32.
The cycle counts come from simulation. The timing figures come from Vivado
2026.1 runs on `simple_mnist_int8` with one placement per configuration and
version. No board was programmed for the study. These results establish
neither on-board throughput nor a general timing improvement across models.
This report uses the committed evidence without rerunning those experiments.
