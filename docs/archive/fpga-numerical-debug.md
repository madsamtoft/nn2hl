# Physical UART numerical investigation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](../fpga.md) and [verification history](../fpga.md).

This is a historical investigation, including measurements made with incorrect
board pins, reset polarity and clock assumptions. Its early Mini pin references
and direct-clock commands are not current Pro instructions. No capture here
establishes successful UART operation with the corrected Pro/PLL model image.
Use [FPGA clocking](../fpga.md) and [the CDC/UART audit](cdc-uart-audit.md)
for the maintained configuration and current verification limits. The older
`fpga_uart_capture.py` command shown below is preserved as historical evidence;
its maintained replacement is `scripts/fpga_uart.py --diagnostic NEW_DIR` with
`--guard-seconds` and `--diagnostic-prefix` (raw TX/RX and timestamped events).

Investigation date: 2026-10-17. Model: `simple_mnist_int8`, P=1, precision
32/24. Commands below run from the repository root. Evidence is retained under
`build/fpga-numerical-debug/`; that ignored directory must be archived separately
to share the bitstream, checkpoints, raw captures and logs.

For the latest onboard-USB232 retry, jumper positions remain unverified. Do not
move onboard jumpers until the board revision/pinout is confirmed and **all
power sources are disconnected**; see the onboard retry section below.

## Findings and confidence

**The measured physical failure is input echo being interpreted as inference
output.** On `/dev/cu.usbserial-110`, sending the saved 784-byte input returns
exactly those 784 bytes. Sending only its first 16 bytes returns those 16 bytes
before the rest of the tensor is sent. There are no additional response bytes
in the two-second capture window. The host terminal has `ECHO=false` and
`ICANON=false`. These bytes cannot be an inference response from the verified
FPGATop, which waits for the complete input tensor.

This establishes the failing boundary as the selected USB UART/physical wiring
path. It does **not** locate the echo electrically: adapter loopback, tied TX/RX,
board routing, or a serial port connected to a different endpoint still require
isolation. It also does not establish whether the FPGA accepted the input.
No physical model output has yet been observed or validated.

**A separate stale-RTL defect is reproduced.** The existing saved
`generated/fpga/simple_mnist_int8/p1/FPGATop.sv` embeds requantization constants
different from the current model. It fails UART simulation against the current
reference even though all input bytes and parameter ROM words are correct.
Its first numerical divergence is Conv requantization element 0. A fresh export
passes every observed intermediate and final comparison. The physical echo is
different from this stale RTL's simulated response; stale constants do not
explain the captured echo.

The initial investigation changed no production arithmetic, scheduler, reset,
constraint, UART protocol or host comparison. The follow-up below adds host
transaction validation and recording; hardware remains unchanged.
An isolated current bitstream was built and programmed into FPGA SRAM; the
original generated RTL and existing Vivado build were preserved.

## Ranked hypotheses

| Rank | Finding or hypothesis | Evidence | Discriminating test |
| --- | --- | --- | --- |
| 1 | **Confirmed:** returned bytes are input echo, not model output | Full capture equals all 784 input bytes; the 16-byte prefix returns before input completion; persists after identified programming | Disconnect the adapter receive wire from the FPGA and repeat the capture. Continued echo localizes it to adapter/host-side wiring; disappearance localizes its source beyond that wire |
| 2 | **Confirmed independent artifact defect:** saved simple_mnist RTL is stale | Two wrong embedded multipliers; exact UART reproduction; correct Conv/ReLU followed by 906 wrong Conv requantization elements | Compare saved/fresh exported RTL against the same immutable HEX files; commands below |
| 3 | **Confirmed identity gap:** historical routed evidence belongs to another model | Existing XPR, log and ROM hierarchy name `mnist_int8`, not `simple_mnist_int8` | Use the isolated matching build and explicit bitstream hash; recover the originally programmed file if historical attribution is needed |
| 4 | **Unconfirmed:** intended FPGA UART is disconnected, held in reset, on different pins, or not the selected port | No genuine 10-byte response follows the echo; real oscillator/reset levels and wiring not measured | After removing echo, observe UART1_RX W17, UART1_TX V17, RESET Y19 and the oscillator; verify the complete request reaches RX |
| 5 | **Unconfirmed:** mapped compute/control differs physically despite correct INIT data | No physical compute trace is available | Only after transport is established, observe accepted-input count, bridge fault/state, stage writes and model output transfers |
| 6 | Low priority: arithmetic or precision mismatch in the fresh build | Current Python, ModelTop and serial RTL simulation agree exactly; every routed parameter word matches | Obtain actual model output before changing arithmetic |

## Intended software-to-FPGA path

1. `training/models/simple_mnist.py` exports quantized ONNX. The export manifest
   selects `artifacts/simple_mnist_int8.onnx`.
2. Extraction produces `artifacts/simple_mnist_int8/model.json`, two weight HEX
   files and two bias HEX files. Model data owns shapes and quantization.
3. `verification/reference/` executes the integer graph and original unfused
   ONNX semantics. Saved integer vectors are under
   `verification/vectors/simple_mnist_int8/`.
4. `ModelLoader`, `SchedulingPlan`, `NodeBuilder` and `ModelExecutor` construct
   P=1 Conv→ReLU→Requantize and Linear→Requantize stages. Flatten is a logical
   row-major view. Two shared activation memories alternate ownership.
5. `FPGATop` connects ModelTop to TensorUartBridge and synchronizes reset release.
   Generated SystemVerilog embeds fixed-point multipliers and names parameter
   initialization files. It does not embed those HEX file contents.
6. Vivado loads that RTL, the BlackBox resource, HEX files and board XDC,
   synthesizes parameter ROMs, places/routes and writes the bitstream.
7. The host writes one tensor over 8N1 UART. The bridge accepts each byte through
   ready/valid packing, the model computes, and the bridge serializes output.
8. `scripts/fpga_uart.py` reads exactly the output tensor's byte count and compares
   raw bytes to the explicitly supplied expectation.

The normal ModelTop test elaborates current source and bypasses UART. It never
tests the saved FPGA export or identifies the programmed image.

## Artifact and bitstream identity

The initial repository revision was
`9e7c20ba9dfd7e12cef425d99577ae416792512b`. During the session the workspace moved
to `d46dd0fad913a986480aa519b78572e45629a5f9`. Production Scala, BlackBox resources
and `scripts/fpga_uart.py` are identical across those revisions. The relevant
concurrent configuration change selected speed grade `-2` instead of `-1`;
the isolated build therefore targets `xc7a200tfbv484-2`. JTAG verifies an
Artix-7 200T, **not package markings or speed grade**. Package verification is
still outstanding. Source hashes and a snapshot are in `source-manifest.json`
and `source-snapshot/` in the evidence directory.

| Artifact | SHA256 |
| --- | --- |
| ONNX | `bdf9687cb3e4b0c3cdc480731ffecd7f0566e286b2d5487587b3148af009a1fc` |
| model.json | `b9ef81dddaefde12cfc3c0357a075b48a972f793b040c6501f3b6325fae170d2` |
| conv_weight.hex | `73c0147db16172616c39c57afed331d5a9414967fb9db43ee718d770ac8aea64` |
| conv_bias.hex | `97469a971433763413dfdff5cd8b9409064ebaf9ea9d4bc394a0db6df838dd8f` |
| fc_weight.hex | `46e852e9b79d3008e74050ed4d3210a76cfe74513610233bf46ae2834490a3d7` |
| fc_bias.hex | `0fbfb57ba420eae30db913fc59402ca717598b6674aece22b09fce07642ac522` |
| saved input_000.hex | `9d27827d90293259de864c1ee1de020cc20ce110e201eee1f84b6418c518d2c7` |
| saved output_000.hex | `311386f917bc3815497090aec1b72b188def4eb664af91d324743a1a29d4112c` |
| saved FPGATop.sv | `aea75a2aba4f1b5ac3da39368166052fad613211102149d1321292cc52f7fe32` |
| isolated current FPGATop.sv | `62fcd31d4eb10d96a45b65dae7935a07e735cecfa011c80a437da30bcb7b066e` |
| programmed isolated .bit | `c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad` |
| raw 784-byte echo capture | `535bad4af97e3d46889593255c320aad6c7d566628bf34b71dfbac40b66a10bd` |

### Historical provenance limits

Strict reference preflight rejects the existing simple_mnist manifest: it lacks
`schema_version`, `test_indices` and `vector_sha256`. Explicit `--allow-legacy`
reports **UNVERIFIED legacy compatibility**, with the current ONNX, JSON,
parameter hashes, precision and canonical cohort layout matching. Historical
vector attestation remains absent. This investigation did not relabel that
manifest or overwrite its vectors.

The preserved input was separately recomputed through every integer node and
the original ONNX graph. All six expanded-node outputs and the final quantized
ONNX output match the saved values exactly. See `recompute.py`, `recompute.json`
and `recomputed/`. This supplies fresh numerical evidence on this input without
claiming historical vector provenance.

The only preexisting `.bit`/DCP/XPR cohort was
`vivado/build/mnist_int8/p1/xc7a200tfbv484-1/FPGATop/board/`.
Its log explicitly uses `RTL_DIR=generated/fpga/mnist_int8/p1` and
`PARAMETER_DIR=artifacts/mnist_int8`; its XPR lists conv1/conv2/fc1/fc2 files.
It is a different network. No original simple_mnist bitstream or original
programming record was available. The image present before this investigation
therefore has **unknown identity**.

The isolated current build is
`build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit`.
`program-matched.log` records SRAM loading to 100%, successful completion,
`isc_done=1`, `init=1`, `done=1` on Digilent cable serial `210357A7D00E`.
This is programming evidence, not configuration readback verification.
One capture started while programming was still running was discarded as
`physical-during-programming-invalid.log`; it is not used for conclusions.
Subsequent captures occurred after programming completed successfully.

### Model interpretation

| Tensor/operation | Shape or format | Quantization |
| --- | --- | --- |
| UART input | `[1,1,28,28]`, 784 signed INT8 values | scale `0.007843137718737125`, zero point 0 |
| Conv weights | `[8,1,3,3]`, 72 signed INT8 | scale `0.005767425522208214` |
| Conv bias/accumulator | 8 biases, INT32 accumulator | scale `4.5234712653238404e-05` |
| Conv/ReLU stored output | `[1,8,26,26]`, 5408 INT8 | scale `0.014171537011861801`, zero point 0 |
| Linear weights | `[10,5408]`, 54080 signed INT8 | scale `0.004181591793894768` |
| Linear bias/accumulator | 10 biases, INT32 accumulator | scale `5.9259582875677286e-05` |
| UART output | `[1,10]`, 10 signed INT8 | scale `0.23597601056098938`, zero point 0 |

Activations/weights are signed 8 bits; biases/accumulators are signed 32 bits.
INT32 node-reference files are not UART output files. NCHW tensors flatten in
C order, with columns varying fastest; Linear traverses the same logical order.
JSON's external `TensorProto.FLOAT` describes ONNX I/O; the hardware boundary
formats are derived from extracted quantization and checked by FPGATop.

## Original host script audit (before the follow-up)

Source: [fpga_uart.py](../../scripts/fpga_uart.py), particularly `load_tensor_sizes`,
`load_tensor`, `read_exactly`, and `main`.

| Check | Result |
| --- | --- |
| Port | Explicit `--port`; no automatic port selection. CH340 `1a86:7523` is `/dev/cu.usbserial-110`; Digilent `0403:6010` exposes two other serial interfaces. Their presence does not identify the model UART |
| Serial settings | 115200 default, eight data bits, no parity, one stop bit; software, RTS/CTS and DSR/DTR flow control disabled; 50 ms read timeout; write timeout is the CLI timeout |
| Encoding | HEX 00–FF and raw binary preserve bits; decimal accepts -128…127 and uses two's complement. Received 80/FF decode to -128/-1 correctly |
| INT32 | Unsupported by design: HEX values above FF are rejected rather than truncated. FPGATop requires INT8 input/output |
| Ordering | One tensor element per byte in file order; UART data bits LSB first. No multibyte element byte order applies |
| Shapes | Products of the first JSON input/output shapes; correct 784/10 here. Script does not enforce all generator restrictions or infer numeric formats from tensor metadata |
| Comparison | Raw quantized byte equality, with signed values printed for diagnosis; no dequantization, tolerance or class-index substitution |
| Writes | Checks complete byte count; `flush()` drains host transmission. Neither operation proves FPGA acceptance |
| Fragmented reads | Accumulates arbitrary nonempty chunks and retries empty reads; tests cover this. Serial packet boundaries are not tensor boundaries |
| Deadline | Checked on empty reads, so an arriving chunk after the nominal deadline can still complete the result. This is a timeout limitation, not the observed numerical cause |
| Buffers | Clears host input on open; does not synchronize the bridge or reset FPGA state. Full capture found no stale bytes before the measured transaction |
| Framing | No header, checksum, transaction ID, acknowledgement or echo rejection. The first ten received bytes are treated as output. This explains the misleading comparison when the physical path echoes input |
| Reset/repeat | Opens one request/response per invocation; no GPIO/reset/ready exchange. Partial or unsolicited requests can leave the bridge faulted until reset. Current RTL simulation verifies repeated complete requests without global reset |
| Reference identity | Paths are explicit, with only length checks. It does not invoke strict provenance validation or bind the reference to a bitstream |

The script accurately reports that its received bytes differ. It cannot decide
whether an unframed byte belongs to an FPGA inference response. Automatically
discarding an input-length echo would conceal the wiring problem and was not
implemented.

## UART, wrapper and handshake contracts

Sources: [FPGATop](../../src/main/scala/top/FPGATop.scala),
[Uart](../../src/main/scala/fpga/Uart.scala),
[TensorUartBridge](../../src/main/scala/fpga/TensorUartBridge.scala),
[ModelTop](../../src/main/scala/top/ModelTop.scala),
[ModelExecutor](../../src/main/scala/generator/ModelExecutor.scala).

- At 100 MHz and 115200 baud the rounded divider is 868 clocks/bit, giving
  approximately 115207.37 baud, 0.0064% high. Both saved and fresh RTL contain
  this divider. Physical oscillator frequency has not been measured.
- RX synchronizes through two registers, validates the start-bit midpoint,
  samples eight bits one bit period apart, and checks the stop bit. Its one-byte
  holding register reports overrun rather than silently overwriting a stalled
  byte. TX holds start, each data bit and stop for a complete divider period;
  `done` occurs after the final stop bit.
- Active-high external RESET asynchronously asserts two release registers.
  The model/bridge use the synchronized reset. The host does not toggle it.
  Board reset polarity and idle level still need physical verification.
- BytesToTensor reinterprets byte bits as SInt. At P=1 it accepts a byte only
  when its packet register is free, holds the packet while stalled, and marks
  element 783 final. At larger P it packs contiguous lanes and a partial final
  mask; this investigation exercises P=1 only.
- TensorUartBridge accepts exactly one input tensor in `receive`, then switches
  to `compute` after the model accepts its final packet. Receiving unexpected
  bytes during compute/transmit, RX framing/overrun, or invalid output
  count/mask/final metadata latches `fault`, requiring reset.
- Output serialization accepts packets only when free, emits contiguous lanes in
  ascending order, preserves INT8 bits, and advances on accepted TX bytes.
  The bridge rearms only after the final TX stop bit completes. No full-tensor
  bridge FIFO or host backpressure wire exists.
- ModelExecutor loads the complete tensor before launch. It swaps ping-pong
  storage after final stage-write acceptance and releases the output tensor
  after its final accepted drain transfer. The UART's slow output naturally
  exercises model backpressure.

The simulation bench checks every accepted input byte, lane mask and final
marker, accepted model outputs, exact serial output bytes, framing, bridge
faults, counts and trailing bytes. It explicitly rejects TX activity before a
complete input tensor is accepted. Two complete requests with inter-byte gaps
pass without reset; a separate 150 ms pause after the first 16 bytes also passes
with no early output. RX jitter, analog signal quality, metastability, malformed
frames, all reset phases and P=2/4 UART operation are not established by these
cases. Production P=1/2/4 execution and numerical semantics were not changed.

## Exported RTL and parameter initialization

Source: [ParameterMemory.v](../../src/main/resources/ParameterMemory.v),
[ParameterMemory.scala](../../src/main/scala/memory/ParameterMemory.scala),
[ParameterFeeders](../../src/main/scala/generator/ParameterFeeders.scala),
[TensorMemory](../../src/main/scala/memory/TensorMemory.scala).

ParameterMemory uses `$readmemh(INIT_FILE, mem)` and an enabled synchronous
one-cycle read. Conv requests a weight for every accepted operand and bias for
its first tap; Linear preserves its consume/address progression and one-cycle
parameter contract. Both cast ROM output bits to signed values. No parameter
contents are reset or loaded through UART.

The four logical ROM specifications are 72×8/address7, 8×32/address3,
54080×8/address16 and 10×32/address4. Serial RTL simulation checks every
behavioral ROM word, not just samples. Fresh and saved exports both load the
*current* HEX files, illustrating how old embedded constants can coexist with
new weights when artifacts are overwritten.

`vivado/scripts/project.tcl` creates a forced project, recursively gathers HDL,
checks referenced INIT paths, adds memory files, sets types/top and updates
compile order. `flow.tcl` sets CWD to the repository root, matching relative
`artifacts/...` paths. This reduces project-cache risk but supplies no immutable
source/reference/bitstream manifest. Generated directories and normal output
paths are reused. Additional stale HDL can still be gathered. Direct `program`
does not rebuild; root FPGA targets regenerate RTL with default clock/baud.
The isolated build explicitly reused only the already simulated export.

`inspect_matched.tcl` opens the routed DCP and exports functional Verilog plus
primitive properties. `parameter-cells.tsv` binds routed hierarchy to these
build-specific module names:

| Logical parameter | Mapped module | Physical RAM cells | Compared words | Differences |
| --- | --- | ---: | ---: | ---: |
| Conv weight | ParameterMemory | 1 | 72 | 0 |
| Conv bias | ParameterMemory__parameterized0 | 1 | 8 | 0 |
| Linear weight | ParameterMemory__parameterized1 | 16 | 54080 | 0 |
| Linear bias | ParameterMemory__parameterized2 | 1 | 10 | 0 |

fpga_rom_audit.py (`scripts/fpga_rom_audit.py`; historical path) reconstructs values from actual
`INIT_00…` and `INITP_00…` properties, using logical address/slice attributes.
The Linear ROM is partitioned into bit planes and address ranges. Each INT32
bias ROM uses a RAMB18 with 18 low bits (16 data + 2 parity) on port A and 14
upper bits in the upper memory half on port B. Every reconstructed HEX file's
SHA256 equals the corresponding original file, as recorded in
`matched-rom-reconstructed/audit.json`.

The decoder intentionally rejects unsupported packing or inconsistent duplicate
slices. A trial against the unrelated historical MNIST mapping encountered
transformed duplicate ranges and was not accepted as a complete ROM audit;
that is not evidence that the historical hardware ROM is defective.

This audit proves initialized contents of the new routed checkpoint. It does
not prove electrical configuration readback or all runtime address/enable
behavior. A full mapped-model simulation was unnecessary to explain the echo.

## Simulation and physical comparisons

All values below use the identical saved input.

```text
Input prefix:          52 1d 7f 4c db 72 58 fa 4e 7b cd ec 21 69 48 61
Python integer:        80 80 b0 80 88 8f 8e 8a 80 80
Original ONNX, INT8:   80 80 b0 80 88 8f 8e 8a 80 80
Current ModelTop:      80 80 b0 80 88 8f 8e 8a 80 80
Fresh FPGATop UART:    80 80 b0 80 88 8f 8e 8a 80 80
Saved FPGATop UART:    80 80 a7 80 80 81 81 80 80 80
Physical first 10:     52 1d 7f 4c db 72 58 fa 4e 7b
Physical full capture: exactly the 784 transmitted input bytes; no response suffix
```

Physical first-ten signed values are
`[82,29,127,76,-37,114,88,-6,78,123]`; expected signed values are
`[-128,-128,-80,-128,-120,-113,-114,-118,-128,-128]`.

| Check | Measured result |
| --- | --- |
| Strict historical preflight | Expected rejection, before simulation |
| Explicit legacy preflight | Available identities match; missing vector attestation reported |
| Fresh software recomputation | All six expanded nodes and final original ONNX match |
| Current ModelTop | 1/1 reference case passes; 157659 cycles |
| Saved serial RTL, two ordinary transactions | Same five final wrong bytes each time; correct input counts |
| Saved serial RTL, intermediate probes | Conv 5408/5408 and ReLU 5408/5408 match; Conv requantization has 906 mismatches; Linear accumulators have 10; final requantization has 5 |
| Current serial RTL, repeated with 31-clock byte gaps | 1568 accepted input bytes, 20 model outputs and 20 serial bytes; all five probed streams have zero mismatches |
| Current serial RTL, pause after 16 bytes | 15000000 idle clocks; no premature TX; all nodes and final output match |
| Physical, before identified programming | Two identical first-ten echo captures |
| Physical, after identified programming | Same first-ten echo; two full captures confirm exact 784-byte echo, including early prefix |
| Diagnostic Python tests | 8/8 pass: fragmented reads, signed bytes, INT32 rejection, echo behavior, bit-plane boundaries, byte tails, parity packing, missing INIT and disagreeing replicas |

The saved export's 32-fractional-bit multipliers are:

| Stage | Saved RTL | Current model/fresh RTL |
| --- | --- | --- |
| Conv requantization | `0xCEE431` | `0xD12FE3` |
| Linear requantization | `0x1290D1` | `0x107530` |

In `saved-probed/run.log`, the first divergence is
`stage_0.requant_io_out`, index 0, cycle 6804722: actual decimal **80**, expected
decimal **81**. Upstream Conv and ReLU streams are entirely equal. This is an
artifact-consistency failure, not a rounding hypothesis. The physical first
divergence occurs earlier: the host receives input-prefix bytes while the model
request is incomplete. Those observations must not be conflated.

## Implementation and physical checks

The historical MNIST routed report uses Vivado 2026.1 build 6511674,
`xc7a200tfbv484-1`, 100 MHz: WNS +0.626 ns, WHS +0.051 ns, WPWS +4.500 ns.
It is not simple_mnist evidence.

The isolated simple_mnist report uses the same tool build, selected
`xc7a200tfbv484-2`, 100 MHz: WNS **+2.564 ns**, WHS **+0.083 ns**, WPWS
**+4.500 ns**; TNS/THS/TPWS zero. All 1624 routable nets are routed; zero routing
errors. There are no unconstrained internal maximum-delay endpoints or missing
register clocks. These margins apply to the selected speed model, pending
package-marking verification.

RESET and UART1_RX lack input delays; UART1_TX lacks output delay. No timing
exceptions are installed. `report_cdc` skips unconstrained external ports and
does not prove the asynchronous UART/reset crossings safe. Methodology reports
15 SYNTH-6 warnings (RAM output registers), four SYNTH-16 address-collision
warnings and three TIMING-18 missing-I/O-delay warnings. Default DRC has no
errors, but retains CFGBVS/configuration-voltage and DSP-pipelining warnings.
These are limits to timing/board signoff, not explanations for byte-perfect
input echo. No timing exceptions or physical optimizations were introduced.

The active XDC assigns FPGA_CLK W19, RESET Y19, UART1_RX W17, UART1_TX V17,
all LVCMOS33, with a 10 ns clock constraint. These assignments and actual bank
voltages/oscillator/reset wiring still need comparison to this board revision.
`dontTouch` retains RX/reset synchronizer registers; physical metastability and
reset release were not measured. JTAG device ID is `0x03636093`. The default
unnamed FTDI cable selection failed; explicit `-c digilent --ftdi-serial
210357A7D00E` succeeded. Serial access used the CH340 port separately, with no
other owner reported by `lsof` and an exclusive open during full captures.

## Reproduction

Do not regenerate the saved vectors or overwrite the original FPGA export
before preserving their hashes. Historical compatibility is explicit:

```bash
python3 -B -m verification.reference.provenance --model simple_mnist_int8 --tests 1
# Expected strict rejection for this historical manifest.
python3 -B -m verification.reference.provenance --model simple_mnist_int8 --tests 1 --allow-legacy
sbt -Dsimulator=verilator -Dmodel=simple_mnist_int8 -Dtests=1 -Dparallelism=1 \
  -Dnn2hl.legacyReferences=true 'testOnly top.ModelTopTest -- -z reference'
```

Replay existing RTL, including real UART FSMs, without elaboration or board I/O:

```bash
CCACHE_DISABLE=1 python3 -B scripts/fpga_uart_sim.py \
  --rtl generated/fpga/simple_mnist_int8/p1/FPGATop.sv \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected verification/vectors/simple_mnist_int8/output_000.hex \
  --work-dir build/fpga-numerical-debug/replay-saved --repeat 2
# Expected nonzero exit for the stale export.
```

`CCACHE_DISABLE=1` avoids a restricted home-cache write in this environment.
Verilator 5.044 and a C++20 compiler are required. The bench is P=1-specific and
observes the exported `network`/`bridge` hierarchy. It neither regenerates RTL
nor silently adjusts the clock divider. `--clock`/`--baud` set the sender timing
and must match elaboration; the bench uses a 10 ns simulation clock period.
`--streams` takes a JSON list of `{signal, expected, bits}` for optional
accepted-stream probes. For example:

```json
[{"signal":"dut.network.executor.stage_0.requant_io_out",
  "expected":"verification/vectors/simple_mnist_int8/nodes/conv_Conv_Requantize/output_000.hex",
  "bits":8}]
```

The isolated export used `EmitCurrent.scala` in the evidence directory:

```scala
package debug
object EmitCurrent extends App {
  (new chisel3.stage.ChiselStage).emitSystemVerilog(
    new top.FPGATop("simple_mnist_int8", 1, 100000000, 115200,
      config.NumericalPrecision(32, 24)),
    Array("--target-dir", "build/fpga-numerical-debug/current-rtl"))
}
```

```bash
sbt 'set Compile / unmanagedSources += baseDirectory.value / "build/fpga-numerical-debug/EmitCurrent.scala"' \
  'runMain debug.EmitCurrent'
CCACHE_DISABLE=1 python3 -B scripts/fpga_uart_sim.py \
  --rtl build/fpga-numerical-debug/current-rtl/FPGATop.sv \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected verification/vectors/simple_mnist_int8/output_000.hex \
  --work-dir build/fpga-numerical-debug/replay-current --repeat 2 --gap-cycles 31
# Add --prefix-pause-cycles 15000000 --repeat 1 to reproduce the prefix pause.
make -f vivado/Makefile build QUANT_MODEL=simple_mnist_int8 PARALLELISM=1 \
  FPGA_PART=xc7a200tfbv484-2 \
  FPGA_RTL_DIR=build/fpga-numerical-debug/current-rtl \
  FPGA_BUILD_ROOT=build/fpga-numerical-debug/matched-build
```

For ROM evidence, open the routed checkpoint with Vivado and run:

```tcl
open_checkpoint build/fpga-numerical-debug/matched-build/board/post_route.dcp
write_verilog -force -mode funcsim build/fpga-numerical-debug/matched-inspect/routed-functional.v
foreach c [lsort [get_cells -hier -filter {REF_NAME =~ ParameterMemory*}]] {
  puts "$c [get_property REF_NAME $c]"
}
# Full scripts also export INIT properties, CDC, methodology, route and exceptions reports.
```

Create `matched-rom-mapping.json` from that hierarchy with the four rows above,
using entries such as
`{"module":"ParameterMemory","file":"artifacts/simple_mnist_int8/conv_weight.hex","bits":8,"signed":true}`.
Mapped module names must be checked again for each build.

```bash
python3 -B scripts/fpga_rom_audit.py \
  --netlist build/fpga-numerical-debug/matched-inspect/routed-functional.v \
  --mapping build/fpga-numerical-debug/matched-rom-mapping.json \
  --output-dir build/fpga-numerical-debug/matched-rom-reconstructed
openFPGALoader -c digilent --ftdi-serial 210357A7D00E --detect
shasum -a 256 build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit
openFPGALoader -c digilent --ftdi-serial 210357A7D00E \
  build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit
# Wait for successful programming completion before starting any transaction.
python3 scripts/fpga_uart.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected verification/vectors/simple_mnist_int8/output_000.hex --timeout 3
python3 scripts/fpga_uart_capture.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected verification/vectors/simple_mnist_int8/output_000.hex \
  --bitstream build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit \
  --output-dir build/fpga-numerical-debug/physical-capture
python3 -B -m unittest discover -s tests -p test_fpga_diagnostics.py -v
```

The capture helper records raw bytes, terminal settings, early-prefix bytes,
stale bytes and input/model/expected/bitstream hashes. It does not remove echo.
Its optional bitstream argument records a file hash and does not independently
verify programming.

## Next experiment and correction boundary

1. Keep the identified bitstream and vectors fixed. Disconnect only the UART
   adapter receive wire from the FPGA and repeat `fpga_uart_capture.py`.
   Echo persisting with RX disconnected proves a path on the adapter side;
   echo disappearing locates its source beyond that connection. Establish
   which USB device and wires actually reach W17/V17 before selecting another
   port or interpreting returned values.
2. Remove any loopback and verify FPGA TX→adapter RX, adapter TX→FPGA RX and
   common ground. Check RESET inactive and the real clock. Repeat the same
   prefix-pause transaction; there must be **zero** response bytes until the
   entire input arrives, then exactly the ten expected bytes.
3. If there is still no response, use a logic analyzer on RX, TX and RESET.
   Only then make a temporary debug build exposing bridge `fault`, received
   count, state and sent count through existing debug pins or a deliberate
   diagnostic response. If accepted-input counts are correct, observe loaded
   activations, selected parameter samples and accepted model output bytes.
   This separates disconnected RX, held reset, compute failure and TX wiring
   without changing arithmetic.

The justified correction for stale RTL is regeneration and an identified build,
which was performed in isolation. No electrical correction is claimed until
the disconnect experiment establishes the echo source. Success so far is a
reproducible localization of the physical mismatch to the serial path, together
with a separate demonstrated stale-artifact failure and a fully matched
software/RTL/routed-ROM cohort for the next physical test.

## Follow-up: guarded host transactions and disconnect experiment

Continued 2026-10-17 from revision
`cbad3d1326cf6e1223fdf89b4144fac025f518ee`. The original evidence directory and
`build/fpga-numerical-debug-evidence.tar.gz` are retained unchanged. New checks,
logs and source snapshots are under `build/fpga-uart-followup/`.

### Current confirmed status

- The original exact input echo remains confirmed by the preserved physical
  captures. Its electrical source is **not yet classified**.
- At both checks during this follow-up, the CH340 UART and Digilent JTAG devices
  were absent; only Bluetooth/debug serial devices were enumerated. No new
  board capture, programming or configuration readback occurred.
- All 31 original model/reference/RTL/build artifacts retain their hashes. All
  recorded generator, hardware and build sources match the identified build;
  the only change among the 70 recorded source/configuration files is the
  intentionally modified host script. Current reference implementation also
  has no changes from the build revision.
- Fresh recomputation into the **new** evidence directory again matches all
  six integer-node reference outputs and the original ONNX quantized output.
  Strict historical preflight still rejects the old manifest. Explicit legacy
  preflight retains the same missing guarantees; these files were not upgraded
  or silently declared provenance-validated.
- The on-disk identified bitstream, routed DCP, exported RTL, initialization
  audit and successful historical programming log match their archived hashes.
  This verifies the available source-to-file cohort. It cannot establish the
  FPGA's configuration **now**, especially if power was removed or another
  image was programmed since the earlier capture.
- Genuine physical inference output remains unobserved. The disconnected-wire
  capture and the subsequent genuine-response comparison are pending physical
  access and confirmation of the wire state.

### Host behavior now implemented

`scripts/fpga_uart.py --diagnostic NEW_DIR` sends a complete request and records
all received traffic without interpreting tensor results, even if `--expected`
is supplied. It pauses after 16 input bytes by default; `--diagnostic-prefix`
selects another incomplete prefix. It continues the remainder of the request
after detecting early traffic so the entire echo can be captured.

Each new recording directory contains:

| File | Meaning |
| --- | --- |
| `tx.bin` | Bytes accepted by successful host serial writes, in order |
| `rx.bin` | All bytes returned by host reads, including stale and early traffic |
| `events.jsonl` | UTC and monotonic elapsed timestamps; request start/end, write requests, accepted write bytes, host-drain completions, received chunks with offsets/HEX, incomplete-input guard, response boundaries, settings and artifact hashes |
| `summary.json` | Capture/error/comparison status, byte counts, stale/early bytes, operator-reported wiring state and whether any result was interpreted |

Timestamps describe **host observations**, not the exact UART bit-arrival time
or FPGA acceptance. A write timeout can leave the physically transmitted count
unknown; the write request and error remain recorded. Directory creation is
exclusive: an existing capture directory is rejected rather than overwritten.
Files are flushed as events occur. Errors and interrupted requests are retained.

Ordinary inference now withholds the **final input byte**, drains the prefix
through the host driver, and listens for `--guard-seconds` (default 0.15 s).
Any bytes observed during this interval are a protocol error: the intended
FPGA cannot produce a result with its input incomplete. Such traffic is never
printed as an FPGA output or passed to the numerical comparison. The final
byte is not sent after this error; **reset/reprogram before retrying an
interrupted normal request**. For a one-element tensor the guard occurs before
its only byte is sent.

This deliberately avoids treating host `flush()` completion as the instant
when the FPGA finishes receiving: a valid fast response could be queued during
the final flush. After the final byte, normal mode accepts fragmented reads to
the exact response size and rejects trailing bytes during another guard window.
Unsolicited bytes already buffered before a normal request are preserved and
rejected; input buffers are no longer silently cleared. The response deadline
is checked even after nonempty reads.

`--trace NEW_DIR` records this guarded inference path. `--bitstream PATH`
records the supplied file's hash only. `--wiring-state` records an operator
declaration (`unknown`, `connected`, or `fpga-tx-disconnected`), **not** an
electrical measurement. Diagnostic exit success means recording completed,
not that a valid inference occurred.

These guards prove that traffic **observed** while input is incomplete is
invalid. USB buffering can delay an echo beyond the guard, so absence of early
bytes is not proof of an authentic response. This unframed protocol still
requires a verified endpoint, wiring and bitstream. No input-length echo is
automatically stripped or accepted as a valid transaction.

Verification: **18/18 focused tests pass**. They cover stale/early/trailing data,
fragmented valid responses queued during final flush, partial writes, timeout
enforcement, raw recordings and timestamps, CLI paths that never print echo as
a tensor, and preservation of existing capture directories, in addition to ROM
decoder checks. Three real-pyserial **pseudo-terminal** scenarios also pass:
full diagnostic echo, normal echo rejection, and a fragmented matching response.
Those pseudo-terminal results are host integration evidence, not FPGA evidence.
See `tests.log`, `host_pty_check.py` and `pty-results.json` in the new directory.
No hardware changes require a new synthesis or timing run.

### Exact disconnect procedure

1. Reconnect the USB UART and JTAG devices if absent. Close terminal programs
   and other serial clients. Run `python3 scripts/fpga_uart.py --list-ports`.
   Identify the CH340 adapter by `USB VID:PID=1A86:7523`; do not select one of
   the Digilent `0403:6010` JTAG interfaces merely because it has a serial name.
   Port names can change after reconnection.
2. Establish that the identified bitstream below is programmed and wait for
   successful completion. If the FPGA lost power, do not assume its restored
   configuration is the previous SRAM image. Keep this configuration fixed
   through the wiring comparison.
3. Disconnect **only FPGA UART1_TX → adapter RXD**. Keep
   **adapter TXD → FPGA UART1_RX** and **adapter GND → FPGA/board GND** connected.
   On the selected XDC, FPGA RX is W17 and FPGA TX is V17; verify the actual
   board connector mapping rather than identifying a wire by colour. Leave the
   detached receive wire insulated from other pins. A floating adapter RX can
   produce noise; noise is not byte-perfect echo.
4. Record that this exact wire is disconnected, then run the diagnostic command
   below. No inference response is expected to reach the host through the
   deliberately disconnected receive connection.

Use a fresh trial directory to preserve every attempt:

```bash
mkdir -p build/fpga-uart-followup
trial_dir=$(mktemp -d "$PWD/build/fpga-uart-followup/trial.XXXXXX")
python3 scripts/fpga_uart.py --list-ports
# Select the enumerated CH340 port; this is its historical name:
uart_port=/dev/cu.usbserial-110

# Check the exact identified candidate before programming, if programming is needed:
python3 - <<'PY'
import hashlib
from pathlib import Path
p = Path('build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit')
assert hashlib.sha256(p.read_bytes()).hexdigest() == 'c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad'
print('Identified bitstream hash matches')
PY
openFPGALoader -c digilent --ftdi-serial 210357A7D00E \
  build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit \
  > "$trial_dir/program.log" 2>&1
# Inspect program.log and wait for successful exit, 100%, isc_done=1 and done=1.
# Only continue once the FPGA-TX-to-adapter-RX wire is confirmed disconnected:
python3 scripts/fpga_uart.py --port "$uart_port" \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --bitstream build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit \
  --diagnostic "$trial_dir/tx-disconnected" \
  --diagnostic-prefix 16 --guard-seconds 0.15 --timeout 2 \
  --wiring-state fpga-tx-disconnected
```

Do not declare `fpga-tx-disconnected` without actually checking the wire. Record
power/reset actions and any jumper changes with the trial. The currently
verified part identity is Artix-7 200T; package/speed-grade markings and real
clock/reset levels still require confirmation as recorded above.

### Classify only the resulting physical evidence

| Observation with the stated wire physically disconnected | Supported conclusion | Next small check |
| --- | --- | --- |
| The same input bytes still return, including the incomplete prefix | Echo reaches adapter RX independently of FPGA TX; inspect the adapter side of the break, loopback jumper, cable shorts, adapter mode/firmware or another endpoint | Separate RX from all other wiring; inspect a TXD↔RXD test link and the exact adapter connector |
| Exact echo disappears | The echo depends on the removed leg; it may originate in board wiring, a shared/incorrect pin or another transmitter on that leg | Verify board TX connector routing, shorts/jumpers and signal on V17 before reconnecting |
| Only random/framing-like bytes remain | A noisy/floating receive input is possible; this does not establish echo or inference output | Observe RX idle level and inspect wiring |
| Capture times out or returns no bytes | Expected for a disconnected receive path; this does not establish that FPGA computation succeeded | Reconnect only the verified FPGA TX path and capture again |

The original captures showed 8N1, 115200, no flow control, terminal ECHO/ICANON
off and no competing owner reported. Current code also opens exclusively and
records RTS/DTR states. Disabling hardware flow control does not by itself
deassert those control lines; the specified three-wire experiment leaves them
unconnected. Terminal display-only local echo cannot explain bytes already
stored in `rx.bin`; OS line-discipline echo was off in the captured transaction.
No adapter EEPROM configuration, loopback switch state or physical jumper has
been read or changed. Inspect the actual adapter model/configuration before
assigning a specific electronic cause. There is no evidence supporting an
arithmetic or parameter-memory correction for this echo.

### Reference → generator → RTL → programmed-file identity

`identity.json` in the new evidence directory records the fresh hash audit.
The JSON scales multiplied by `2**32`, rounded as in
`Requantize.scala`'s `Math.round`, give Conv `0xD12FE3` and Linear `0x107530`.
Those constants occur in the identified current export; the preserved saved
export still has `0xCEE431` and `0x1290D1`. HEX paths are bound to all four
parameter digests and to the zero-difference routed-ROM audit. Changing HEX
files alone cannot update multipliers embedded during elaboration.

The identified current export is
`62fcd31d4eb10d96a45b65dae7935a07e735cecfa011c80a437da30bcb7b066e`.
The associated `.bit` remains
`c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad`.
The existing successful programming log belongs to that unchanged file cohort;
the new follow-up does not claim a new programming event. Reprogramming that
file after reconnection, with its hash and successful log captured in the trial,
reestablishes the programmed-file identity. Neither a supplied filename nor
the current unavailable JTAG device proves configuration readback.

Avoid `fpga-program-only` against an unidentified historical output path. The
original saved export remains deliberately preserved for the stale-constant
reproduction. No reference regeneration, retraining, arithmetic, memory or
constraint modifications were performed during this continuation.

### Capture the first genuine response after resolving echo

After the disconnect result locates and removes the echo source, reconnect
**verified FPGA TX → adapter RX**, leave adapter TX→FPGA RX and GND intact,
and reset/reprogram the identified image before a fresh transaction if any
normal request was interrupted. Derive a ten-byte expectation from the saved
successful FPGATop UART simulation, checking every saved frame against the
integer reference:

```bash
python3 - "$trial_dir" <<'PY'
import sys
from pathlib import Path
root = Path(sys.argv[1])
sim = bytes(int(v, 16) for v in Path('build/fpga-numerical-debug/current-probed/uart-output.hex').read_text().split())
ref = bytes(int(v, 16) for v in Path('verification/vectors/simple_mnist_int8/output_000.hex').read_text().split())
assert len(ref) == 10 and sim and len(sim) % 10 == 0
assert all(sim[i:i+10] == ref for i in range(0, len(sim), 10))
with (root / 'sim-response.hex').open('x') as f:
    f.write(''.join(f'{v:02X}\n' for v in sim[:10]))
PY
python3 scripts/fpga_uart.py --port "$uart_port" \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected "$trial_dir/sim-response.hex" \
  --bitstream build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit \
  --trace "$trial_dir/genuine-response" --wiring-state connected --timeout 3
```

Required evidence is zero stale/early/trailing bytes, a complete request, exactly
ten returned bytes **`80 80 b0 80 88 8f 8e 8a 80 80`**, the matching raw trace,
and a successful identified programming record. This comparison has **not** yet
run on physical hardware during the continuation. The smallest next experiment
is still the confirmed-wire-disconnected diagnostic capture.

## Onboard USB232 retry: board revision and physical access pending

Retry on 2026-10-17; new evidence is under
`build/fpga-onboard-uart-retry/`. Earlier directories and archives are preserved.
The user reports new photographs showing an EmbedFire board, `USB232` and
yellow jumpers near TX/RX markings. The photographs themselves, exact PCB
revision, matching schematic and original pin spreadsheet were not available
in this workspace. The silkscreen description alone does not establish jumper
pin numbers, orientation, electrical levels or FPGA package connections.

### What the available board documentation establishes

EmbedFire's official [Artix-7 product
index](https://doc.embedfire.com/products/link/zh/latest/fpga/ebf_xilinx-artix7.html)
links its board data package. Its [Shengteng board
guide](https://doc.embedfire.com/fpga/must_read/zh/latest/doc/introduction_of_fpga/FPGA/ebf_fpga_shengteng/fpga_shengteng.html)
documents separate USB serial and Xilinx-download connections. For its Mini,
it specifies J9 net pairs `TXD↔RX` and `RXD↔TX`; the Pro uses J12. The package
listing includes CH340 drivers, hardware schematics and separate Mini/Pro pin
spreadsheets. These are **family-level leads**, not verification of this PCB.
The guide also describes an intentional echo test using its factory image;
that image's behavior must not be confused with ModelTop inference.

| Question | Confirmed evidence | Still required |
| --- | --- | --- |
| Which physical connector is UART? | User reports `USB232`; vendor documents a USB serial connector | Match the actual connector to a USB enumeration change and its schematic nets |
| Does it also provide JTAG? | Earlier captures identified separate CH340-family `1a86:7523` and Digilent `0403:6010` devices; vendor describes separate serial/download connections | Confirm which cable reaches each device on this setup; an exposed Digilent serial interface is not automatically the model UART |
| Converter | Historical serial USB identity is consistent with the CH340 family | Read actual converter marking/schematic; G/C/other variant and supply/IO levels are unverified |
| Jumper routing | Vendor Mini's candidate net pairs are listed above | Actual model/revision, reference designator, numbered pads, pin-1 orientation, traces and jumper positions |
| FPGA pads | Current XDC uses UART RX W17 and TX V17, LVCMOS33 | Revision-matched carrier/core-board mapping and bank voltage; no schematic proving these paths is present |
| Possible local loopback | A direct converter TXD-to-RXD connection would return input without FPGA computation | Establish whether the actual jumper arrangement shorts these nets; yellow-cap orientation is not evidence by itself |
| Baud/clock | Existing RTL uses 100 MHz/115200, divider 868, 8N1; host disables all flow control | Actual oscillator and line levels on this board revision |

The XDC itself states that its pin map is transcribed and unverified. It cites
`升腾mini引脚绑定映射表.xlsx`, which is not in this checkout. No constraints were
changed to fit a guessed onboard connector. A `USB232` label also does not
establish that signals at the jumper header use RS-232 voltage levels: identify
the actual transceiver and level-shifting circuit from the matching schematic.

### Actual retry measurements

The read-only `openFPGALoader --scan-usb` retry reported **No USB devices
found**. `fpga_uart.py --list-ports` enumerated only the system debug and
Bluetooth ports. `lsof /dev/cu.usbserial-110` reported that the historical path
does not exist; this is not a finding that an available port has no owner.
See `usb-scan.txt`, `ports.txt` and `port-owner.txt`.

A short raw diagnostic was actually attempted with this recognizable payload:

```text
00 ff 55 aa 01 80 7f fe 12 34 56 78 9a bc de f0
```

```bash
python3 -u scripts/fpga_uart.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input build/fpga-onboard-uart-retry/short-probe.hex \
  --diagnostic build/fpga-onboard-uart-retry/short-attempt \
  --diagnostic-short-input --diagnostic-prefix 16 \
  --guard-seconds 0.15 --timeout 2 --wiring-state unknown
```

Result: **device-open failure**, `SerialException: No such file or directory`.
`short-attempt/summary.json` records error status, `tx_bytes=0`, `rx_bytes=0`
and `result_interpreted=false`; both binary files are empty. These are a failed
attempt's records, **not a measurement of a silent or echo-free UART**. No new
physical TX/RX bytes, waveform, echo-isolation result or inference response
were obtained. Sending the full tensor was consequently deferred.

### Minimal diagnostic-script extension

`--diagnostic-short-input` now explicitly permits a nonempty input shorter than
the model tensor, only with `--diagnostic`. Ordinary inference still requires
all 784 bytes. Trace metadata retains the actual model size, records
`complete_tensor=false`, never labels the short probe a complete model request,
and records `reset_required=true` after a completed short capture. Any receive
bytes observed while that probe remains incomplete are recorded as early.
The CLI prints that the FPGA must be reset before another request. This avoids
inventing a 16-element model JSON merely to exercise the serial converter.

**22/22 focused tests pass**, including CLI rejection outside diagnostic mode,
short-probe metadata and unchanged complete-request behavior. No hardware,
arithmetic, memory, quantization, UART FSM or pin constraints were modified.
A separate real-pyserial pseudo-terminal test also recorded the exact 16-byte
short-pattern echo with model size 784, incomplete-request metadata and no
tensor interpretation (`pty-result.json`). This is host testing, not FPGA data.
A diagnostic RTL build would not resolve the current missing-device/revision
boundary, so none was built or programmed.

### Power-off jumper verification and isolation plan

**Do not apply a numbered or physical-orientation jumper instruction until the
matching PCB revision and schematic are confirmed.** The generic wire-removal
procedure earlier in this document does not identify the pads in an onboard
jumper block. The current evidence does not support telling the operator to
rotate a cap or remove an upper/lower/left/right jumper.

First record the board and core-board identifiers/revisions, converter marking,
jumper reference designator and every jumper-header label/pin-1 marker. Obtain
the corresponding schematic and carrier-to-core mapping. With all power
disconnected, verify which header pads belong to these four nets:

| Net to establish | Required routing if the candidate Mini documentation matches |
| --- | --- |
| Converter TXD output | Host bytes toward the FPGA RX net |
| Converter RXD input | FPGA TX bytes toward the host |
| FPGA RX | Through the core-board connector to W17 if the current XDC is correct |
| FPGA TX | Through the core-board connector to V17 if the current XDC is correct |

Do not probe a BGA ball directly. Use the schematic's accessible labelled
header/test pads and connector mapping. Record continuity and any intentional
series components; a missing continuity beep alone does not prove no path.

Only **after** this pinout verification, use the following configurations.
Before every jumper change, disconnect DC power, USB232 power/data, JTAG and
any other power/back-power connection, then confirm board power is off. Change
only the identified UART links, preserve board ground routing and avoid joining
two driven outputs. Reconnect power/cables only with jumpers secured. Power
removal loses the identified SRAM configuration: reprogram and record the known
bitstream before each FPGA-dependent trial.

| Configuration | Verified-net operation, not a guessed pad orientation | Observation to record |
| --- | --- | --- |
| Original | Record the existing cap positions and net connections unchanged | Exact short-pattern TX/RX, preexisting/early/late bytes |
| Isolate FPGA TX | Open only FPGA TX→converter RXD; retain converter TXD→FPGA RX and board GND | Echo unchanged, disappearing, different bytes, or no bytes |
| Isolate converter from FPGA | Open both data links; keep converter USB/GND as documented | Any received data without a converter loopback |
| Intentional converter loopback, optional | Only with both FPGA data nets isolated, join verified converter TXD output to converter RXD input | Exact recognizable echo verifies this host/converter path only |
| Restore inference | Remove intentional loopback; restore both verified FPGA data links | No early traffic; exactly ten genuine response bytes after 784 inputs |

If echo survives the isolated-FPGA-TX configuration, the return path is on the
converter side of that break; inspect converter-side links and shorts. If it
disappears, the removed leg participates, but that does not distinguish board
shorts, an incorrect pin or FPGA transmission. Random bytes from a floating RX
are not proof of echo. The intentional loopback's echo is expected and must
never count as FPGA inference. **No row has a physical result yet.**

Map the USB connector without changing jumpers by recording USB/serial lists
before and after connecting only the stable board's USB232 data cable. Then
identify the JTAG probe separately. This is needed to bind a serial path to the
photographed connector; historical VID/PID alone is insufficient. Check the
identified port owner once it exists, and retain 115200/8N1/no-flow-control
settings in each trace. The previously observed terminal ECHO/ICANON settings
were off; those settings are not new measurements in this retry.

### Reconnect and capture sequence

Use fresh output subdirectories for every configuration. Once the actual port
and original jumper state have been identified, repeat the short command above
with a **new** `--diagnostic` directory and the enumerated port. Report the
physical configuration beside the capture. A successful short probe has left
an incomplete model request; **reset/reprogram before sending any full tensor**.

After pinout confirmation, echo isolation and restoration, recheck/program the
identified candidate using the earlier exact-hash procedure and wait for
successful JTAG completion. Then run:

```bash
python3 scripts/fpga_uart.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --bitstream build/fpga-numerical-debug/matched-build/board/nn_simple_mnist_int8.bit \
  --diagnostic build/fpga-onboard-uart-retry/full-connected-001 \
  --diagnostic-prefix 16 --guard-seconds 0.15 --timeout 2 --wiring-state connected
```

The port and `connected` declaration must reflect the actual setup. This command
has **not** been run on a connected FPGA during this retry. Inspect raw events
before interpreting a response. If the restored full transaction is clean,
run guarded normal mode with a new `--trace` directory and `--expected` from the
saved successful UART simulation, as above. A legitimate response is exactly
`80 80 b0 80 88 8f 8e 8a 80 80` for the preserved vector, with no early, stale
or trailing traffic.

`identity.json` in this retry records unchanged original artifacts, current
multipliers `0xD12FE3`/`0x107530`, matched 54170 parameter words, current RTL
hash `62fcd31d4eb10d96a45b65dae7935a07e735cecfa011c80a437da30bcb7b066e`
and candidate bitstream hash
`c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad`.
Current programming is unverified. The historical reference remains explicitly
legacy/unverified; the prior fresh numerical recomputation and matching
simulation evidence are preserved.

Only after the first physical vector passes should a second vector be prepared
in a separate attested cohort, simulated through the same UART RTL, and then
sent without overwriting the preserved references. Repeat a complete consecutive
request as well. These physical comparisons are pending, not passed tests.
The immediate blockers are the missing USB interfaces and unconfirmed board
revision/jumper pinout. The next physical experiment is the recorded short
pattern with the original links unchanged, followed by the **verified-net,
power-off** FPGA-TX isolation trial if echo is present.

### Repeated physical retry, started 2026-10-17 17:48 UTC

Evidence is retained separately in `build/fpga-onboard-uart-retry-2/`.
An outside-sandbox USB scan again reported **No USB devices found**. Serial
enumeration and `/dev/cu.*` listed only debug-console and Bluetooth ports; no
CH340 or Digilent interface was available. The existing raw 16-byte diagnostic
was retried using `short-probe.hex`, `--diagnostic-short-input`, prefix 16,
0.15 s guard and 2 s timeout, with a fresh `short-attempt` directory.
It failed opening `/dev/cu.usbserial-110` with `No such file or directory`.
The recorded counts are zero TX/zero RX, with no inference interpretation.
This is an access failure, not an echo-isolation or FPGA result.

All 31 original artifact files still match their recorded hashes. The identified
candidate bitstream retains SHA256
`c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad`;
current FPGA programming remains unverified. Earlier evidence archives were
hashed and preserved. No additional source, constraints or hardware changes,
new synthesis, full-tensor transmission or physical inference were performed.

The pending prerequisites remain: connect USB232 and JTAG to the Mac running
this workspace, and identify the PCB/core-board revision with its matching
schematic and jumper pinout. Leave the jumpers unchanged until that mapping
is established. Once available, resume the original-state short capture and
the verified-net power-off isolation plan above; no electrical echo source is
assigned without those measurements.

### Fresh retry, 2026-10-17 17:51 UTC

New evidence: `build/fpga-onboard-uart-retry-3/`. `commands.json` records
exact command arguments, UTC boundaries, exit codes and log paths. Rechecked
serial enumeration, the USB tree, serial IORegistry entries and the historical
port owner. Only debug-console and Bluetooth serial interfaces were present;
`/dev/cu.usbserial-110` did not exist. Both sandboxed and outside-sandbox
`openFPGALoader --scan-usb` returned **No USB devices found**. Thus no current
USB identity, connector association, port ownership, active serial settings or
FPGA configuration could be verified. The missing path is not an idle port.

The actual raw diagnostic command was:

```bash
python3 -u scripts/fpga_uart.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input build/fpga-onboard-uart-retry-3/short-probe.hex \
  --diagnostic build/fpga-onboard-uart-retry-3/short-attempt \
  --diagnostic-short-input --diagnostic-prefix 16 \
  --guard-seconds 0.15 --timeout 2 --wiring-state unknown
```

Requested pattern: `00 ff 55 aa 01 80 7f fe 12 34 56 78 9a bc de f0`.
Result: device-open failure, **zero TX bytes, zero RX bytes**, no inference
interpretation. The empty `tx.bin`/`rx.bin`, timestamped `events.jsonl` and
`summary.json` preserve this failed attempt; there are no measured transaction
or echo timing results. No full tensor was sent, and no programming occurred.

Reopened the official vendor guide linked above: it specifies Mini J9
`TXD↔RX`, `RXD↔TX`, separate USB serial/download connections, and a **9600-baud
factory echo test**. These remain family documentation, not this board's
verified wiring or programmed behavior. The production implementation remains
115200/8N1/no flow control with divider 868 for 100 MHz. Do not switch to the
factory-test baud or rotate jumpers based on these examples. Actual converter
variant, voltage, numbered jumper pads, PCB revision and W17/V17 routing remain
unconfirmed. No physical jumper configuration or isolation result is claimed.

`identity.json` freshly confirms all 31 original files unchanged, current RTL
SHA256 `62fcd31d4eb10d96a45b65dae7935a07e735cecfa011c80a437da30bcb7b066e`
and candidate bitstream SHA256
`c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad`.
Both saved UART-simulation responses equal the ten-byte reference
`80 80 b0 80 88 8f 8e 8a 80 80`, decoded as signed INT8
`[-128, -128, -80, -128, -120, -113, -114, -118, -128, -128]`.
This rechecks saved simulation evidence; it is not a new simulation or physical
comparison, and does not upgrade the legacy reference provenance.

No source, RTL, constraint or test changes were needed for this retry.
**Next experiment:** connect USB232 and the JTAG probe to this Mac with jumpers
unchanged; correlate enumeration with each connector, then repeat the short
capture. Supply the carrier/core-board revisions, converter marking and
matching schematic/header pinout before the power-off isolation procedure.
The echo source and physical input/output counts remain unresolved; all
jumper-isolation configurations and genuine inference comparisons are pending.

### Reconnected UART retry, 2026-10-17 17:54 UTC

**New physical measurement: the recognizable short pattern is echoed exactly.**
Evidence is in `build/fpga-onboard-uart-retry-4/`, particularly
`short-connected/{tx.bin,rx.bin,events.jsonl,summary.json}` and `analysis.json`.
The CH340-family device now enumerates as `/dev/cu.usbserial-110`,
`VID:PID=1A86:7523`, location `1-1`. `lsof` reports no owner for either its
callout or tty path. No JTAG probe was enumerated by the outside-sandbox scan;
the UART's presence does not verify FPGA availability or configuration.
The physical USB232 connector association still needs operator confirmation.

The initial sandboxed serial open returned `Operation not permitted` with
zero traffic (`short-attempt/`); retrying outside the sandbox succeeded:

```bash
python3 -u scripts/fpga_uart.py --port /dev/cu.usbserial-110 \
  --model artifacts/simple_mnist_int8/model.json \
  --input build/fpga-onboard-uart-retry-4/short-probe.hex \
  --diagnostic build/fpga-onboard-uart-retry-4/short-connected \
  --diagnostic-short-input --diagnostic-prefix 16 \
  --guard-seconds 0.15 --timeout 2 --wiring-state unknown
```

```text
TX: 00 ff 55 aa 01 80 7f fe 12 34 56 78 9a bc de f0
RX: 00 ff 55 aa 01 80 7f fe 12 34 56 78 9a bc de f0
```

The port recorded 115200 baud, eight data bits, no parity, one stop bit,
all flow control disabled, `ECHO=false` and `ICANON=false`. RTS and DTR were
true; their physical connections remain unverified. At 17:54:50.523280 UTC the
host accepted the 16-byte write, and at 17:54:50.580488 UTC the read returned
all 16 identical bytes, about 57.2 ms later. They arrived during the
incomplete-input guard, with only 16/784 bytes supplied. No preexisting bytes
or further bytes were observed through capture end at 17:54:52.711613 UTC.
These are host observation times, not wire-level arrival measurements.

The capture flags a protocol violation and never interprets a tensor result.
This reproduces echo and rules out an intended FPGATop inference response;
it does not distinguish a converter-side loopback, board short, different
endpoint or FPGA running another image. Terminal line-discipline echo was off.
No verified-net isolation has been performed, and no jumper was changed.

All 31 original artifact files still match. The candidate bitstream remains
`c4981f567c54ddd5cc4312a303c27e6d5d7f2d29065501a9253cd54139d54bad`;
its current programming is unverified. No full tensor was sent: this short
probe can leave the intended bridge partway through loading, so reset or
reprogram before another model request. No new simulation or source change
was necessary. Physical inference remains unobserved.

**Next experiment:** identify the actual carrier/core-board revision and
numbered UART jumper nets from its schematic/silkscreen, and reconnect JTAG.
Then, with all power disconnected before changing links, open only the verified
FPGA-TX→converter-RXD link while retaining converter-TXD→FPGA-RX and ground,
reprogram the known image, and repeat the short capture in a new directory.
Do not choose a cap by upper/lower/left/right position without that pinout.
Unchanged echo across this break would place the return path on the adapter
side; disappearing echo would establish dependence on the removed leg only.
The board-specific isolation procedure awaits those identifiers and wiring
evidence; no electrical source is assigned yet.
