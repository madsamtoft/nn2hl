# Training and model preparation

## Overview

Training prepares model data for the reusable Chisel generator. The implemented flow is quantization-aware training (QAT) on the selected device → ONNX with quantization metadata → extracted JSON and parameter HEX files → Scala model loading. Training and extraction do not execute hardware or establish numerical equivalence; continue with [verification](verification.md) after preparing artifacts.

The examples use root commands. [training/Makefile](../training/Makefile) owns training/export and shared Python dependency setup; [extract/Makefile](../extract/Makefile) owns extraction/inspection. The root Makefile delegates to them. Both include the same [config.mk](../config.mk), and command-line overrides propagate through recursive Make. Python runs from the repository root even with `make -C`, preserving imports and root-relative interpreter/input paths.

Install the Python environment as described in [README](../README.md) and [requirements](../notes/REQUIREMENTS.md). Dependencies are listed in [training/requirements.txt](../training/requirements.txt), without version pins. Installation is explicit, never a training/extraction prerequisite. Scala generation and simulation require the separate hardware toolchain.

## Models and datasets

[training/models/__init__.py](../training/models/__init__.py) defines `MODEL_SPECS`, including dataset compatibility. All registered models currently permit only `mnist`. The dataset loader downloads the training split to repository-root `data/`, applies `ToTensor()`, and returns grayscale float32 images in `[0, 1]` and digit labels. The export example is a zero tensor `[1, 1, 28, 28]`; GAN training substitutes a `[1, 100]` generator example.

`N` below is training batch size. Export fixes it to 1.

| Training name | Architecture | Input → output | Training task |
| --- | --- | --- | --- |
| `simple_mnist` | Conv 1→8, 3×3 without padding; ReLU; Flatten; Linear 5408→10 | `[N,1,28,28]` → `[N,10]` logits | Cross-entropy classification |
| `mnist` | Two padded 3×3 Conv layers (32, 64 channels), ReLU/2×2 MaxPool; Flatten; Linear 3136→128→10; Softmax | `[N,1,28,28]` → `[N,10]` probabilities | Negative log-likelihood of clamped probabilities |
| `mlp` | Flatten; Linear 784→256→128→64→10, ReLU between hidden layers | `[N,1,28,28]` → `[N,10]` logits | Cross-entropy classification |
| `denoising_cnn` | Three padded 3×3 Conv layers, channels 1→8→8→1; two ReLUs | `[N,1,28,28]` → `[N,1,28,28]` pixels | Mean squared error |
| `gan` | Paired dense generator and convolutional discriminator | Generator: `[N,100]` → `[N,1,28,28]`; discriminator: image → `[N,1]` | Alternating adversarial training with binary cross-entropy |
| `small_resnet` | Padded stem Conv; three two-Conv residual blocks with projection when needed; Flatten; Linear | `[N,1,28,28]` → `[N,10]` logits | Cross-entropy classification |

The registry also exposes `gan_generator` and `gan_discriminator`, but the GAN task rejects standalone instances: train with `--model gan`. Those names are not in Make's `MODELS` list. Training `gan` exports only its generator for inference.

Standard tasks use Adam. Denoising ignores labels, adds fresh Gaussian noise with standard deviation 0.25, clips noisy inputs to `[0, 1]`, and targets the clean image. Its final output is not clipped. GAN training maps real images to `[-1, 1]`, samples 100-dimensional Gaussian noise, and uses separate Adam optimizers for generator and discriminator.

The trainer does not set a random seed, create a validation split, or report classification accuracy/denoising quality. Printed losses are means over training batches. Architecture details for three selected models are in [model notes](../notes/MODELS.md).

Training support exceeds hardware support. In particular, `small_resnet` needs unsupported Add and residual branches. Extraction can preserve other operators that the Scala loader cannot execute. See [architecture](architecture.md) for the current operator boundary, batch-size-one requirement, and single tensor chain.

## Configuration and entry points

[training/train.py](../training/train.py) is invoked as `python -m training.train`. Its `--model` and `--dataset` arguments are required even though Make provides defaults.

| Make variable | Python argument | Default | Meaning |
| --- | --- | --- | --- |
| `MODEL` | `--model` | `simple_mnist` in Make | Registered training model |
| `DATASET` | `--dataset` | `mnist` in Make | Dataset compatible with the model |
| `BATCH_SIZE` | `--batch-size` | 64 | Positive training batch size; does not change export batch size |
| `EPOCHS` | `--epochs` | 5 | Positive epoch count |
| `LEARNING_RATE` | `--learning-rate` | `1e-3` | Positive finite Adam learning rate |
| `DEVICE` | `--device` | `cpu` | Force CPU by default; `auto` uses CUDA when available, and `cuda` requires CUDA |
| No Make argument forwarding | `--max-batches` | Unset | Positive limit per epoch for a smoke run |
| No Make argument forwarding | `--output-dir` | Repository-root `artifacts/` | Training/export destination |
| `PYTHON` | Interpreter selection | `.venv/bin/python` on Linux, `.venv/Scripts/python.exe` on Windows, `python3` on macOS | Override if the selected interpreter differs from the prepared environment |

| Make target | Behavior |
| --- | --- |
| `ensure-dependencies` | Install `training/requirements.txt` using `PYTHON` |
| `train` | Train and export ONNX, weights, and manifest; no extraction |
| `extract` | Extract manifest-selected ONNX; `ONNX_FILES` instead selects explicit paths |
| `train-onnx` | Run `train`, then `extract` in sequential recursive recipes |
| `inspect` | Validate and print the manifest-selected ONNX model |
| `compile-model` | Elaborate `top.FPGATop` from existing extracted artifacts; no training |

Standalone equivalents are `make -C training [train]`, `make -C extract [extract]`, and `make -C extract inspect`. Omitted targets select training/export or extraction respectively. Use `make -C training ensure-dependencies` for shared Python setup. Each Makefile has a `help` target.

`train-onnx` waits for training/export to succeed before extraction, including under `make -j`. Extraction alone never trains: missing manifests or ONNX files fail through the existing Python validation. Both workflows are phony and always execute when selected; there is no timestamp cache that could reuse stale quantization metadata. QAT/export remain a single Python operation, with no separate QAT or quantization Make switches. Extracted outputs stay beside the selected ONNX, and reference/hardware/test recipes remain at the root.

`make all` has independent `train-onnx` and `test` prerequisites. Testing retrains through `test-single`, so this can duplicate training and overlap artifact writes under `make -j`. Use `train-onnx` for preparation or the ordered `test-single` workflow in [verification](verification.md).

## Quantization and export

[training/quantization.py](../training/quantization.py) applies FX `prepare_qat_fx` with QNNPACK backend configuration. Moving-average min/max observers and fake quantization request signed INT8, per-tensor symmetric activations and weights, range `[-128, 127]`, zero-point zero, and observer epsilon `2**-12`. QAT uses the device selected by `DEVICE`. There is no `--qat` switch, floating-point-only training mode, post-training quantization target, or INT4 flow.

Training parameters remain floating point; fake quantization simulates rounding/clipping. QAT can run on CUDA, while ONNX export moves the prepared model to CPU. Before export, observers are disabled to freeze statistics while fake quantization remains enabled. Thus `_qat.pt` holds a QAT state dictionary, and `_int8.onnx` is a QDQ (QuantizeLinear/DequantizeLinear) graph, not a guarantee that every ONNX operation or external input is integer. Quantization coverage and supported exported operators must be checked.

[training/export.py](../training/export.py) exports on CPU in evaluation mode with ONNX opset 17, the legacy exporter (`dynamo=False`), input/output names `input` and `output`, embedded parameters (`external_data=False`), and fixed example shapes. No dynamic axes are declared.

| Artifact | Default location | Consumer |
| --- | --- | --- |
| QAT state dictionary | `artifacts/<model>_qat.pt` | Python model state; not a standalone model object |
| QDQ ONNX | `artifacts/<model>_int8.onnx` | Inspection, extraction, ONNX Runtime reference setup |
| Export manifest | `artifacts/<training-name>_exports.json` | Model-based inspection/extraction |
| Extracted model | `artifacts/<model>_int8/model.json` | Scala loader and integer references |
| Parameters/operator inventory | Same extracted directory, `.hex` and `operators.txt` | Hardware/reference parameters and inspection |

For `gan`, the inference stem is `gan_generator`: `gan_generator_qat.pt`, `gan_generator_int8.onnx`, and `gan_generator_int8/`. The manifest is `gan_exports.json`. `gan_checkpoint.pt` contains both networks and their optimizers and is saved each epoch; other standard tasks do not save that paired checkpoint.

A custom `--output-dir` relocates weights, ONNX, and the GAN checkpoint. The manifest stays in repository-root `artifacts/` and records relative ONNX paths. Extraction writes a directory alongside each ONNX file with the same stem. It stages the whole input set before publishing and does not copy to Scala test resources. Existing destination directories are merged, not cleared.

Extraction is implemented in [extract/](../extract), with `training.extract` as a compatibility entry point. It requires compatible quantization metadata, quantizes parameters and INT32 biases, and writes two's-complement HEX values. Scala loading and reference generation still use fixed repository-root artifact paths: custom export destinations work for inspection/extraction but are not automatically discovered by those consumers. Prepare artifacts at the default location for the examples below.

## Practical workflow

Prepare and inspect a small model:

```bash
make train-onnx MODEL=simple_mnist
make inspect MODEL=simple_mnist
```

Override training settings:

```bash
make train-onnx MODEL=mlp DATASET=mnist BATCH_SIZE=32 EPOCHS=2 LEARNING_RATE=0.0005
```

Use the Python entry point for a limited run or custom destination (these options are not forwarded by Make):

```bash
python -m training.train --model simple_mnist --dataset mnist --epochs 1 --max-batches 1 --output-dir /tmp/nn2hl-training
python -m training.inspect_onnx --model simple_mnist
python -m training.extract --model simple_mnist
```

This updates `artifacts/simple_mnist_exports.json` to point to `/tmp/nn2hl-training`. A limited run exercises the preparation path; it does not establish model quality or hardware correctness. Retrain at the default destination before following default hardware workflows.

To inspect or extract existing default-location exports without retraining:

```bash
python -m training.inspect_onnx simple_mnist_int8
python -m training.extract artifacts/simple_mnist_int8.onnx
make extract ONNX_FILES="artifacts/simple_mnist_int8.onnx artifacts/mlp_int8.onnx"
```

The explicit extraction example requires both named files. `QUANT_MODEL` selects the extracted model stem for downstream workflows, not a training mode:

```bash
make compile-model MODEL=simple_mnist QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

The Make default `PARALLELISM=1` matches current execution. Training `BATCH_SIZE` is independent of hardware batch size 1. The command generates FPGA RTL but does not verify it; proceed to [verification](verification.md) and [FPGA workflows](fpga.md).

## Troubleshooting and extensions

| Symptom | Check/action |
| --- | --- |
| Import errors or wrong Python | Install requirements in the interpreter selected by `PYTHON`; on macOS activate the environment or pass `PYTHON=.venv/bin/python` |
| MNIST download/access failure | Check network access and permissions for `data/`; there is no Make dataset-path override |
| Unknown model/dataset or rejected pairing | Check `MODEL_SPECS`, `DATASETS`, and per-model datasets; standalone GAN instances cannot use the paired task |
| Invalid counts or learning rate | Batch size, epochs, and max batches must be positive; learning rate must be positive and finite |
| Missing/invalid manifest or ONNX | Run training successfully or select an existing ONNX explicitly; inspect the manifest after custom output runs |
| FX QAT or ONNX export failure | Inspect the model's traceable operations, example shape, and installed PyTorch/ONNX stack; export requires the legacy fake-quantization path |
| Missing quantization or unsupported extraction node | Inspect QDQ coverage and exported operators; an `_int8` filename alone is insufficient |
| Scala rejects extracted data | Check [operator/graph constraints](architecture.md), default artifact placement, and `PARALLELISM=1`; training success is not hardware support |

To register a model, add its factory and dataset tuple to `MODEL_SPECS` and use an existing task or implement the `Network`/`RunSettings` task contract in `training/tasks/`. Add its training name to `config.mk`'s `MODELS` if it should participate in `test-all`/`test-single`. Adding a dataset also requires permitting it in the model's dataset tuple. See [model notes](../notes/MODELS.md) for extension examples and [the operator skill](../.agents/skills/add-operator/SKILL.md) when hardware operator support must be added.
