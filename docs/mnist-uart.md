# MNIST images and UART input

Run from the repository root with the environment in [requirements](requirements.md).
Select artifacts matching the already programmed FPGA. Generation never trains,
exports production models, programs the board or changes permanent references.

```bash
# One original MNIST test image, quantized input and both expected outputs.
python3 -B -m scripts.generate_digits --model mnist_int8 --digit 5 \
  --output build/uart-mnist-digit5 --pytorch

# All digits, selecting the first test-set sample of each label deterministically.
python3 -B -m scripts.generate_digits --model mnist_int8 \
  --output build/uart-mnist-all --pytorch

# Exact UART comparison against the integer reference; autodetect one CH340.
python3 -B scripts/fpga_uart.py --model artifacts/mnist_int8/model.json \
  --input build/uart-mnist-digit5/5.hex --input-format hex \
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
| `D.hex`, `D.bin` | 784 quantized INT8 input bytes, respectively text HEX and binary |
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
