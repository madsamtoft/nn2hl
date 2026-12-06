# Training and artifact preparation

Python owns QAT, ONNX export and extraction; Chisel consumes the resulting data.
Training success establishes neither model quality nor hardware compatibility.
Install the [requirements](requirements.md) first and run from repository root.

## Models

The registry is [training/models/__init__.py](../training/models/__init__.py).
Selecting a model also selects its dataset. `housing_mlp` uses California Housing and
`sms_cnn` uses the UCI SMS Spam Collection.
All other registered models use MNIST. Training batch size is configurable;
export and hardware batch size are 1.

| `MODEL` | Model structure | Exported input → output (batch omitted) |
| --- | --- | --- |
| `simple_mnist` | Conv 1→8 (3×3, unpadded), ReLU, Flatten, Linear 5408→10 | `[1,28,28]` → `[10]` logits |
| `mnist` | Two padded Conv/ReLU/MaxPool stages (32/64 channels), Flatten, Linear 3136→128→10, Softmax | `[1,28,28]` → `[10]` probabilities |
| `mlp` | Flatten, Linear 784→256→128→64→10 with hidden ReLU | `[1,28,28]` → `[10]` logits |
| `housing_mlp` | Linear 8→32→16→1 with hidden ReLU | `[8]` → `[1]` regression prediction |
| `sms_cnn` | Two rectangular Conv/ReLU/MaxPool stages, Flatten, Linear 640→2 | `[128,1,160]` → `[2]` ham/spam logits |
| `denoising_cnn` | Three padded Conv stages, channels 1→8→8→1 | `[1,28,28]` → `[1,28,28]` pixels |
| `gan` | Paired generator/discriminator training; only dense generator exported | `[100]` → `[1,28,28]` |
| `small_resnet` | Stem, residual blocks and classifier | `[1,28,28]` → `[10]`; unsupported Add/branches in hardware |

Registered standalone
`gan_generator`/`gan_discriminator` names are not independent training tasks;
train with `MODEL=gan`. See [operator/graph limits](architecture.md#supported-operators-and-fpga-interface).

[training/datasets.py](../training/datasets.py) downloads the MNIST training split
into `data/` and uses `ToTensor()`. Classification uses labels; denoising adds
clipped Gaussian noise (standard deviation 0.25) and targets clean images. GAN
training uses real images in `[-1,1]` and 100-dimensional Gaussian noise.
For California Housing, the provider standardizes the eight input features and
returns one float32 target per row. Regression uses mean squared error.
The trainer has no fixed seed, validation split or quality/accuracy evaluation;
reference input seeds do not make training deterministic.

### SMS classification

The provider downloads and caches the tab-separated corpus at
`data/sms_spam/SMSSpamCollection`. It keeps the text and labels in memory and
encodes each message on access. Ham maps to 0 and spam to 1.
The dataset is by Almeida and Hidalgo. [UCI SMS Spam Collection](https://doi.org/10.24432/C5CC84)

For inference, `training.sms_spam.encode_sms(text).unsqueeze(0)` produces the
float32 ONNX input. The first 160 characters select one of 128 ASCII channels
at each position. Non-ASCII characters select `?`, and unused positions stay
zero in every channel. The 1×5 and 1×3 convolutions preserve width and produce
8 and 16 channels respectively. Each ReLU is followed by 1×2 max pooling,
reducing width from 160 to 80 and then 40. The classifier flattens 640 features
and trains the two logits with cross-entropy.

```bash
make train-onnx MODEL=sms_cnn EPOCHS=1
make reference-only MODEL=sms_cnn REFERENCE_SEED=42
make test-model MODEL=sms_cnn PARALLELISM=1
make test-model MODEL=sms_cnn PARALLELISM=2 DUALPORT=true PIPELINING=1
```

The first two commands produce the exported model and integer reference vectors.
Both simulation commands currently stop during scheduling. The default hardware
sweep excludes this model. See [rectangular convolution support](architecture.md#rectangular-convolution).

## Commands and defaults

| Command | Effect |
| --- | --- |
| `make train MODEL=mnist` | QAT and export; no extraction |
| `make extract MODEL=mnist` | Extract manifest-selected existing ONNX; never trains |
| `make train-onnx MODEL=mnist` | Train/export, then extract, in order |
| `make inspect MODEL=mnist` | Validate/print manifest-selected ONNX |
| `make reference MODEL=mnist REFERENCE_SEED=42` | Train/export/extract, then generate references |
| `make reference-only MODEL=mnist REFERENCE_SEED=42` | Generate references from existing artifacts; can overwrite that source's cohort |
| `make compile-model MODEL=mnist PARALLELISM=1` | Emit complete Mini RTL and identity; no training or simulation |

Use `reference` for initial preparation, not preservation of a trusted dataset.
Archive existing artifacts/vectors before deliberate regeneration. Full physical
verification only prepares references when absent; see [FPGA operation](fpga.md).

[config.mk](../config.mk) defaults: `MODEL=simple_mnist`,
`BATCH_SIZE=64`, `EPOCHS=5`, `LEARNING_RATE=1e-3`, `DEVICE=cpu`. `auto`/`cuda`
are Python device alternatives. For example:

```bash
make train-onnx MODEL=housing_mlp EPOCHS=2 BATCH_SIZE=32
make extract ONNX_FILES="artifacts/mnist_int8.onnx artifacts/mlp_int8.onnx"
```

[training/Makefile](../training/Makefile) owns training/dependency recipes;
[extract/Makefile](../extract/Makefile) owns extraction/inspection. Both support
`make -C <directory> help`; Python and relative input/interpreter paths are still
resolved from repo root. `train-onnx` orders its steps under `make -j`.
`make all` has independent preparation/test prerequisites and can duplicate
training or overlap artifact writes: prefer an explicit workflow.

## Quantization and artifact identities

[training/quantization.py](../training/quantization.py) uses FX QAT with QNNPACK,
per-tensor symmetric signed INT8 activations/weights, range `[-128,127]`, zero
point 0 and observer epsilon `2**-12`. Export disables observers, retains fake
quantization, moves the model to CPU and writes a fixed-shape ONNX Q/DQ graph
(opset 17, `dynamo=False`, embedded parameters). There is no FP32-only, `--qat`,
post-training-quantization or INT4 mode. `_int8.onnx` does not imply every ONNX
node or external tensor is integer.

| Artifact | Default path |
| --- | --- |
| QAT state dictionary | `artifacts/<stem>_qat.pt` |
| ONNX Q/DQ graph | `artifacts/<stem>_int8.onnx` |
| Export manifest | `artifacts/<training-name>_exports.json` |
| Extracted graph | `artifacts/<stem>_int8/model.json` |
| Quantized parameters and inventory | Same directory, `.hex` files and `operators.txt` |

The stem normally equals `MODEL`; `gan` uses `gan_generator` and
`gan_exports.json`. `gan_checkpoint.pt` also stores both networks/optimizers.
`QUANT_MODEL` selects downstream artifact/reference identity: `<MODEL>_int8`,
`gan_generator_int8` for GAN, or an already supplied `_int8` name unchanged.
Training names remain the registry's base names.

[extract/](../extract) preserves explicit changed-format Q/DQ boundaries as
Requantize operations, quantizes weights and INT32 biases and writes
two's-complement HEX. It stages the selected input set before publishing;
existing destinations are merged, not cleared. It does not mirror models into
Scala test resources. Extraction support is broader than execution support.

## Python-only options and extensions

`python -m training.train` requires only `--model`. `--max-batches`
limits an epoch and `--output-dir` relocates exports; Make does not forward these
two options. A custom export still updates the manifest under root `artifacts/`;
extraction follows that manifest and writes beside its ONNX. The Scala loader,
reference generator and physical runner expect default artifact locations and do
not automatically discover custom output directories.

To add a training model, register its factory and dataset name in `MODEL_SPECS` and
reuse a task or implement the existing `Network`/`RunSettings` contract in
`training/tasks/`. Add it to Make's `MODELS` only when it should participate in
training/test workflows. New hardware operators require separate extraction,
loader, generator and reference support; see [architecture](architecture.md).
Continue with [testing and strict references](testing.md) after extraction.
