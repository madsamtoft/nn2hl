# MNIST images and UART input

Run from the repository root with the environment in [requirements](requirements.md).
Select artifacts matching the already programmed FPGA. Generation never trains,
exports production models, programs the board or changes permanent references.

```bash
# One original MNIST test image, raw/quantized inputs and both expected outputs.
python3 -B -m scripts.generate_digits --model mnist_int8 --digit 5 \
  --output build/uart-mnist-digit5 --pytorch

# All digits, selecting the first test-set sample of each label deterministically.
python3 -B -m scripts.generate_digits --model mnist_int8 \
  --output build/uart-mnist-all --pytorch

# Exact UART comparison against the integer reference; autodetect one CH340.
python3 -B scripts/fpga_uart.py --model artifacts/mnist_int8/model.json \
  --port /dev/cu.usbserial-140 \
  --input build/uart-mnist-digit5/5.quantized-i8.hex --input-format hex \
  --expected build/uart-mnist-digit5/5.expected.hex
```

Use a new output directory each time to preserve previous evidence. Add
`--port /dev/cu.usbserial-140` if needed, substituting the actual adapter.
`--artifacts-dir PATH` selects another artifact root; the directory must contain
`<model>.onnx`, `<model>/model.json` and its parameter files. `--pytorch` additionally
requires `<base-model>_qat.pt` and freezes observers before inference. Omit that
flag when the original checkpoint is unavailable. `--data-dir PATH` selects the
MNIST cache; downloading requires explicit `--download`. `--sample-index N`
with `--digit D` selects a specific test image and checks its label.

Supported selections are `simple_mnist_int8`, `mnist_int8`, and `mlp_int8`.
They use the repository's MNIST training convention. Unknown preprocessing,
non-float ONNX inputs, mismatching ONNX/JSON input metadata or quantization,
non-INT8 UART tensors, and inputs other than `[1,1,28,28]` fail explicitly.
This script does not infer preprocessing for arbitrary third-party models.

For each digit `D`, generation writes:

| File | Representation |
| --- | --- |
| `D.png` | Original lossless 28×28 grayscale MNIST image |
| `D.input-float.npy` | Training/ONNX float32 input, `[1,1,28,28]` |
| `D.raw-u8.hex`, `D.raw-u8.bin` | 784 original unsigned grayscale pixels, HEX and binary |
| `D.quantized-i8.hex`, `D.quantized-i8.bin` | 784 trusted ONNX-quantized INT8 input bytes |
| `D.hex`, `D.bin` | Compatibility aliases for the quantized input |
| `D.expected.hex` | Exact integer-reference output for UART comparison |
| `D.onnx.hex`, `D.onnx.npy` | Quantized and original float ONNX final outputs |
| `D.pytorch.npy`, `D.pytorch-input.hex` | Optional original QAT output and observed input fake-quantizer codes |
| `report.json` | Labels, test indices, predictions, exact integer differences, scales, precision and file hashes |

HEX uses two hexadecimal digits per line, with negative INT8 encoded in two's
complement. The existing UART loader sends those bytes unchanged. Binary and HEX
payloads are identical. C-order flattening preserves NCHW: at batch/channel zero,
byte `28*row + column` belongs to that pixel. PNG intensities are never inverted.

The report separates classification errors from numerical comparisons. A wrong
predicted class with an exact FPGA/integer match is a classification error.
A differing FPGA output is a hardware/reference mismatch, even when its argmax
matches the label. ONNX/integer differences and PyTorch/export differences are
recorded independently, without tolerance. UART `--expected` remains exact.
The script's manual reports are not schema-v2 trusted reference cohorts.

The UART host receives the ten model output bytes followed by eight unsigned
little-endian execution-cycle bytes. It prints the cycles separately, including
on numerical mismatch; expected HEX files still contain only the ten outputs.
See [execution-cycle boundaries and response format](fpga.md#uart-response-and-execution-cycles).

## FPGA input modes

`FPGA_INPUT_MODE=quantized` is the generation default for every model, including
GAN latent vectors and the denoising CNN. It forwards INT8 bytes unchanged.
Only `simple_mnist`, `mnist` and `mlp` support `raw-uint8`. Select their external
preprocessing explicitly; ONNX alone cannot establish the preceding transform:

```bash
make compile-model MODEL=mnist PARALLELISM=1 FPGA_INPUT_MODE=raw-uint8 \
  FPGA_INPUT_CONTRACT=mnist-totensor-f32-v1
# Optional synthesis only, without programming:
make fpga-synth MODEL=mnist PARALLELISM=1 FPGA_INPUT_MODE=raw-uint8 \
  FPGA_INPUT_CONTRACT=mnist-totensor-f32-v1
```

The contract asserts that the selected artifact was trained for original grayscale
MNIST with the repository's `ToTensor()` preprocessing. Do not select it for an
external export whose preprocessing is unknown. Generation checks the supported
model name, float32 NCHW shape, current training transform over all 256 intensities,
one direct ONNX input QuantizeLinear consumer, and matching ONNX/extracted
scale, zero point and INT8 format. Other contracts/models fail explicitly;
shape alone never selects a transform. Denoising training adds random clamped
noise; its external contract is deliberately unsupported.

`scripts/input_quantization.py` applies the actual training transform and existing
ONNX Runtime `quantize_reference` to every pixel. Thus float32 division by 255,
float32 scale, nearest/ties-even rounding, signed zero point and saturation follow
the trusted ONNX path, including known differences from PyTorch fake quantization.
No floating-point arithmetic is generated in hardware. The 256 byte entries are
embedded as eight constant Boolean truth tables in one combinational
`InputQuantizer` before `BytesToTensor` in `TensorUartBridge`. This shares one
lookup across P=1/2/4, adds zero registers/cycles and can accept a byte each clock
when the packer is ready. Existing packer backpressure and UART rate limits apply.
There is no full raw-input buffer or conversion pass.

Elaboration writes `input-config.json`; `identity.json` includes the complete
configuration, table hash, ONNX/model hashes and relevant preprocessing/oracle
source hashes. Changes invalidate RTL and project/bitstream reuse. The programming receipt also
binds the selected mode and current input configuration to the accepted RTL
identity hash, including when reusing a bitstream without rebuilding. Generation
recomputes the configuration before accepting reuse. `ModelTop`, its internal
quantization, and its execution counter are unchanged: reception and lookup
finish before input commit starts execution timing. The response stays ten INT8
outputs followed by eight little-endian cycle-count bytes.

After programming the matching raw build within your authorized board workflow:

```bash
python3 -B -m scripts.fpga_uart --port /dev/cu.usbserial-140 \
  --model artifacts/mnist_int8/model.json --input-mode raw-uint8 \
  --identity generated/fpga/mnist_int8/p1/identity.json \
  --input build/uart-mnist-digit5/5.raw-u8.bin --input-format binary \
  --expected build/uart-mnist-digit5/5.expected.hex

# Verify every paired sample using existing guards, traces and cycle decoding:
make verify-uart MODEL=mnist FPGA_INPUT_MODE=raw-uint8 \
  FPGA_INPUT_CONTRACT=mnist-totensor-f32-v1 \
  FPGA_UART_IDENTITY=generated/fpga/mnist_int8/p1/identity.json \
  FPGA_UART_SAMPLES=build/uart-mnist-digit5 UART_PORT=/dev/cu.usbserial-140
```

Raw transfers require an identity and `.raw-u8.hex`/`.raw-u8.bin` filename with a
matching format. Quantized transfers reject these raw filenames. A supplied
identity must match both selected model and input mode. The identity describes
the bitstream you selected; UART has no bitstream-readback protocol, so it cannot
prove what is physically programmed. Preserve the identity from the programmed
build. For quantized builds use `--input-mode quantized` with
`D.quantized-i8.hex` and the quantized build's identity.

`verify-uart` without `FPGA_UART_SAMPLES` retains strict saved INT8 reference
cohorts. Raw verification requires paired samples: arbitrary signed regression
inputs need not be reachable from unsigned pixels. The paired-sample path checks
artifact/file hashes, precision, contract, tensor sizes, and raw-to-quantized LUT
equality before sending. It checks the same integer expected outputs in either
mode and reports cycles separately. Manual sample reports remain distinct from
schema-v2 regression cohorts. Full `fpga-verify` can also use these samples; it
reuses their artifacts and does not generate a separate reference cohort.

### Synthesis evidence

A matched wrapper-only check with the saved `mnist_int8` table used Vivado
2026.1, `xc7a200tfbv484-2`, P=1, 784 input bytes, 10 output bytes and a 10 ns
clock applied during synthesis. It measured:

| Resource / estimate | Quantized | Raw UInt8 | Change |
| --- | ---: | ---: | ---: |
| Logic LUTs | 149 | 158 | +9 |
| FFs | 184 | 183 | −1 |
| BRAM / DSP | 0 / 0 | 0 / 0 | 0 |
| Estimated setup WNS (ns) | 6.475 | 6.428 | −0.047 |
| Estimated RX-data→packer delay (ns) | 0.635 | 1.886 | +1.251 |

The raw table's constant sign bit permits one packer register to disappear.
The compact constant-logic implementation therefore needs no arithmetic
alternative or extra pipeline stage for this table. These results apply to the
isolated UART wrapper, not full-model placement/routing or every retrained table.
The out-of-context check has no physical clock-buffer location, so its skew and
routing estimates do not establish routed 100 MHz timing. No board was programmed.
Reproduce the RTL with `fpga.InputQuantizerSynthesis` as described in
[testing](testing.md). Local evidence from this check is under
`build/input-quantization-evidence/mnist/synth-final/`.

## Numerical contract and source trace

[training/datasets.py](../training/datasets.py) loads the **training** split with
`mnist_transform()` (`torchvision.transforms.ToTensor()`). For an MNIST uint8
pixel `p`, this produces float32 `p / 255`, shape `[1,28,28]`; the loader adds
batch `N`. There is no centering, mean/std normalization, inversion or resizing.
[training/tasks/standard.py](../training/tasks/standard.py) passes classification
inputs through unchanged. `simple_mnist` and `mnist` consume NCHW convolutional
inputs; `mlp` flattens them internally. All three therefore share preprocessing.
`mnist` ends with Softmax probabilities; the other two return logits.

[training/quantization.py](../training/quantization.py) prepares FX QAT with
QNNPACK backend configuration, moving-average min/max observers, per-tensor
symmetric signed INT8 activations/weights, range `[-128,127]`, `reduce_range=False`
and epsilon `2**-12`. PyTorch still receives float32 tensors; fake quantizers
simulate quantization. Scales are learned through observers, not fixed at `1/255`.

[training/export.py](../training/export.py) exports the frozen QAT model with
float32 input/output and explicit QuantizeLinear/DequantizeLinear (Q/DQ), opset 17.
The selected `model.json` retains original ONNX input type `TensorProto.FLOAT`;
its **quantization metadata** specifies hardware representation. These fields
describe different boundaries, not contradictory types.
[extract/quantization.py](../extract/quantization.py) reads static Q/DQ scales and
zero points. [ModelLoader](../src/main/scala/model/ModelLoader.scala) and the
execution plan consume the extracted integer representation.

The FPGA UART boundary takes already quantized signed INT8 values.
[BytesToTensor](../src/main/scala/fpga/TensorUartBridge.scala) uses `asSInt`;
it performs no float preprocessing, pixel normalization or input quantization.
Sending raw `FF` consequently supplies `-1`, not a white pixel's correct value.

[verification/generate_reference.py](../verification/generate_reference.py)
starts with random quantized integers, not accuracy samples. For float ONNX inputs
it supplies `(q - zero_point) * scale`; it also runs the extracted integer graph.
The digit generator reuses its `quantize_reference`, `dequantize`, `write_hex`
and `generate_node_references` implementations, and the shared training transform.
It checks exact input Q/DQ replay and exact quantized ONNX final output equality
between original float input and hardware replay. Original operators run on the
CPU with graph optimization disabled, matching the existing reference policy.
Node files needed by the existing oracle are written only in a disposable directory.

## Investigation of the saved MNIST artifacts, 2026-10-19

The previous script selected the first **test** sample per label, with no dataset
transform. `convert('L')` left the original MNIST pixels unchanged, and PNG saving
was lossless. HEX and binary contained raw unsigned grayscale values `0..255`,
in correct row-major order, with channel/batch dimensions implicit. Transport and
length were compatible; the numerical input was incompatible with the model.

For the saved `artifacts/mnist_int8.onnx` (SHA256
`a7e1dcc03206d13a95fac83ba14cf22e7b4002d596686b790830121285f17ce1`),
the input scale is `0.007843137718737125`, zero point `0`, signed INT8.
Quantization is float32 division by that saved scale, nearest rounding with ties
to even, zero-point addition, then clipping to `[-128,127]`. Execution uses the
shared ONNX QuantizeLinear oracle rather than a separately implemented formula.
The following are actual oracle results after training preprocessing:

| Raw pixel | Float32 training/ONNX input | INT8 | UART HEX byte |
| ---: | ---: | ---: | --- |
| 0 | 0.0 | 0 | `00` |
| 64 | 0.250980406999588 | 32 | `20` |
| 127 | 0.49803921580314636 | 63 | `3F` |
| 128 | 0.501960813999176 | 64 | `40` |
| 192 | 0.7529411911964417 | 96 | `60` |
| 255 | 1.0 | 127 | `7F` |

Pixel 255 must therefore transmit **`7F`**, not `FF` or `80`. Float32 details
matter: the saved scale is slightly greater than `2/255`, and pixel 127 does not
quantize to 64. Do not replace the oracle with `pixel/2` rounding. Other trained
models may have different observer scales; no trained `simple_mnist`/`mlp`
artifacts were available here, so no production scales are claimed for them.
Their preprocessing is identical and their selected metadata controls conversion.

An exhaustive check of all 256 levels against the original saved PyTorch QAT
input fake quantizer found a pre-existing export/runtime boundary difference at
pixel `3`: QAT gives `1`; ONNX QuantizeLinear gives `2`. This reflects floating
arithmetic at a rounding boundary, not a different training transform. A single
UART byte cannot reproduce both codes simultaneously. The generator follows the
trusted ONNX/integer contract, saves observed QAT input codes separately with
`--pytorch`, and reports exact differences. Production exports and quantization
semantics were not changed to conceal this discrepancy.

The preserved raw-byte `digits/5.hex` gives the integer reference output
`[1,6,6,0,45,28,6,17,8,10]`, exactly reproducing the reported FPGA output.
The corrected sample at test index 8 gives
`[0,0,0,0,0,127,0,0,0,0]` in PyTorch/ONNX/integer final INT8 outputs: prediction 5.
This explains the observation without establishing a hardware fault.

Generation was executed for all ten first-label test samples using the saved
trained MNIST artifacts and original QAT checkpoint. Indices for digits 0–9 were
`[3,2,1,18,4,8,11,0,61,7]`. All ten final INT8 vectors agreed exactly across
PyTorch, ONNX and the integer oracle; PyTorch/ONNX float outputs also agreed
exactly for this cohort. Predictions were `[0,1,2,8,4,5,6,7,8,9]`: 9/10 correct,
with digit 3 classified as 8 by every oracle. Digits 1, 3, 5 and 7 each contained
one pixel with the QAT/ONNX input-code discrepancy, without a final-output change.
These ten samples are not an accuracy benchmark or exhaustive equivalence proof.

The generated cohort is in `build/uart-mnist-investigation/all-digits/`; previous
`digits/` files were preserved. No FPGA transaction, synthesis, simulation or
programming was executed during this investigation.

Focused regression tests run with:

```bash
python3 -B -m unittest discover -s tests -p test_generate_digits.py -v
```

They exercise all three architectures using disposable calibrated QAT exports
(no training), local synthetic MNIST-format IDX fixtures, all 256 pixel levels,
actual ONNX input Q-node equality, shared integer output equality, training
transform equality, signed HEX/UART decoding, ordering, clipping, rounding ties,
deterministic selection and invalid metadata. Real trained MNIST sample checks
are the separate executed generation described above. General Python regression
coverage uses `python3 -B -m ci.run_python`.

Executed checks: the focused suite passed 7 tests; the full Python runner passed
173 tests, with no skips. A separate read-only check against the saved trained
MNIST ONNX input QuantizeLinear confirmed exact codes at all 256 pixel levels,
unchanged pixels in all ten original PNGs, 784-byte HEX/binary/UART equality,
and unchanged recorded artifact/generated-file hashes. `git diff --check` passed.
