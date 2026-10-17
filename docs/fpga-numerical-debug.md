# Physical UART numerical investigation

Investigation date: 2026-10-17. Model: `simple_mnist_int8`, P=1, precision
32/24. Commands below run from the repository root. Evidence is retained under
`build/fpga-numerical-debug/`; that ignored directory must be archived separately
to share the bitstream, checkpoints, raw captures and logs.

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

No production arithmetic, scheduler, reset, constraint, UART protocol or host
comparison changes were made. Diagnostic tools and focused tests were added.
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
4. `ModelLoader`, `ExecutionPlan`, `NodeBuilder` and `ModelExecutor` construct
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

## Host script audit

Source: [fpga_uart.py](../scripts/fpga_uart.py), particularly `load_tensor_sizes`,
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

Sources: [FPGATop](../src/main/scala/top/FPGATop.scala),
[Uart](../src/main/scala/fpga/Uart.scala),
[TensorUartBridge](../src/main/scala/fpga/TensorUartBridge.scala),
[ModelTop](../src/main/scala/top/ModelTop.scala),
[ModelExecutor](../src/main/scala/generator/ModelExecutor.scala).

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
  when its beat register is free, holds the beat while stalled, and marks
  element 783 final. At larger P it packs contiguous lanes and a partial final
  mask; this investigation exercises P=1 only.
- TensorUartBridge accepts exactly one input tensor in `receive`, then switches
  to `compute` after the model accepts its final beat. Receiving unexpected
  bytes during compute/transmit, RX framing/overrun, or invalid output
  count/mask/final metadata latches `fault`, requiring reset.
- Output serialization accepts beats only when free, emits contiguous lanes in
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

Source: [ParameterMemory.v](../src/main/resources/ParameterMemory.v),
[ParameterMemory.scala](../src/main/scala/memory/ParameterMemory.scala),
[ParameterFeeders](../src/main/scala/generator/ParameterFeeders.scala),
[TensorMemory](../src/main/scala/memory/TensorMemory.scala).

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

[fpga_rom_audit.py](../scripts/fpga_rom_audit.py) reconstructs values from actual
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
  -Dnn2hl.allowLegacyReferences=true 'testOnly top.ModelTopTest -- -z reference'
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
