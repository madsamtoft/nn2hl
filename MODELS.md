# Used Models

The first shared-memory hardware example is defined in
[Minimal convolution model specification](docs/minimal_conv_model.md), including
commands to train and export the registered tiny_conv regression model.

This guide covers the standard networks in [training/models/](training/models/):

| CLI name | Class | Task | Output per image |
| --- | --- | --- | --- |
| `tiny_conv` | `TinyConv` | Synthetic regression (dataset: `tiny_conv`) | One 3x3 image from a 4x4 input |
| `mlp` | `MLP` | Digit classification | 10 class logits |
| `simple_mnist` | `SimpleMNIST` | Digit classification | 10 class logits |
| `denoising_cnn` | `DenoisingCNN` | Image denoising | One 28×28 grayscale image |

MNIST is the dataset; Simple MNIST is the small convolutional classifier. The CNN section describes the denoising network, although both image networks use convolutions. The architecture explanations describe tradeoffs of the implemented networks, not measured accuracy or FPGA performance.

## Training set and shared training procedure

The three MNIST models use the `mnist` loader in [training/datasets.py](training/datasets.py). It downloads the MNIST training split into `data/` and applies `ToTensor()`. Each image becomes a float32 tensor of shape `[1, 28, 28]` with values in `[0, 1]`. There is no additional normalization or augmentation in the loader. Each sample is an `(image, digit_label)` pair.

TinyConv instead uses the `tiny_conv` synthetic dataset: 256 signed 4x4
images paired with 3x3 diagonal-window sums, trained with MSE. It requires no
download. Use `--model tiny_conv --dataset tiny_conv --qat`; see the linked
minimal-model document for the complete training/export commands.

The loader also returns a zero-valued float32 `example_input` of shape `[1, 1, 28, 28]` for QAT preparation and ONNX export. Below, `N` denotes batch size; image tensors use `[batch, channels, height, width]`. Export uses the example's batch size of one and does not declare dynamic dimensions.

[training/train.py](training/train.py) shuffles training batches and uses these defaults:

| Setting | Default |
| --- | --- |
| Batch size | 64 |
| Epochs | 5 |
| Optimizer | Adam |
| Learning rate | `1e-3` |
| Classification loss | `CrossEntropyLoss` |
| Denoising loss | `MSELoss` |

Each batch performs a forward pass, computes the task loss, backpropagates gradients, and updates parameters with Adam. The printed epoch loss is the arithmetic mean of batch losses. The script does not create a validation split, report test accuracy or denoising metrics, or set a random seed.

For classification, targets are integer digit labels and outputs are logits $z\in\mathbb{R}^{10}$. For a batch with labels $y_n$, cross-entropy is

$$
\mathcal{L}_{\mathrm{CE}}=-\frac{1}{N}\sum_{n=1}^{N}\log\left(\frac{\exp(z_{n,y_n})}{\sum_{k=0}^{9}\exp(z_{n,k})}\right).
$$

`CrossEntropyLoss` incorporates log-softmax, so neither classifier has a final softmax layer. The predicted digit is $\arg\max_k z_k$.

## Multi-Layer Perceptron (`mlp`)

The MLP flattens each image and applies four fully connected layers, all with biases.

| Stage | Operation | Output shape | Trainable parameters |
| --- | --- | --- | ---: |
| Input | Grayscale image | `[N, 1, 28, 28]` | 0 |
| Flatten | Preserve batch dimension | `[N, 784]` | 0 |
| Hidden 1 | Linear 784 → 256, ReLU | `[N, 256]` | 200,960 |
| Hidden 2 | Linear 256 → 128, ReLU | `[N, 128]` | 32,896 |
| Hidden 3 | Linear 128 → 64, ReLU | `[N, 64]` | 8,256 |
| Output | Linear 64 → 10 | `[N, 10]` | 650 |
| **Total** | | | **242,762** |

A dense layer computes $u_j=\sum_i W_{ji}x_i+b_j$, and ReLU computes $\sigma(u)=\max(0,u)$ elementwise. With $h_0$ the flattened image,

$$
h_\ell=\sigma(W_\ell h_{\ell-1}+b_\ell),\quad \ell=1,2,3,
\qquad z=W_4h_3+b_4.
$$

Training uses clean MNIST images and digit labels with cross-entropy. Each dense layer has $d_{\mathrm{out}}(d_{\mathrm{in}}+1)$ parameters, including biases.

**Network choices:** Linear layers and ReLU provide a straightforward baseline for weighted sums and activations. Decreasing widths compress the representation toward ten digit scores. Flattening removes the explicit image grid: dense layers do not share a local feature detector across positions. Every pixel connects to every first-layer neuron, making that layer the dominant parameter cost.

## Simple MNIST (`simple_mnist`)

This classifier detects local features with one convolution, then classifies the flattened feature maps. Both learned layers include biases.

| Stage | Operation | Output shape | Trainable parameters |
| --- | --- | --- | ---: |
| Input | Grayscale image | `[N, 1, 28, 28]` | 0 |
| Features | Conv2d 1 → 8, 3×3, stride 1, padding 0; ReLU | `[N, 8, 26, 26]` | 80 |
| Flatten | Channel, row, column order | `[N, 5408]` | 0 |
| Output | Linear 5408 → 10 | `[N, 10]` | 54,090 |
| **Total** | | | **54,170** |

For the stride-one convolutions used in these models,

$$
u_{o,h,w}=b_o+\sum_{c=0}^{C_{\mathrm{in}}-1}\sum_{i=0}^{K-1}\sum_{j=0}^{K-1}
W_{o,c,i,j}\,x_{c,h+i-P,w+j-P},
$$

where $P$ is zero padding and values outside the image are zero. This follows the cross-correlation convention of `Conv2d`, without reversing the kernel. With dilation one, a spatial dimension becomes

$$
H_{\mathrm{out}}=\left\lfloor\frac{H_{\mathrm{in}}+2P-K}{S}\right\rfloor+1.
$$

Here $K=3$, $P=0$, and $S=1$, so 28 becomes 26. The forward pass is

$$
z=W_{\mathrm{fc}}\operatorname{flatten}(\sigma(\operatorname{Conv}(x)))+b_{\mathrm{fc}}.
$$

Training uses clean images and digit labels with cross-entropy.

**Network choices:** Eight 3×3 filters share weights across image locations and capture local spatial structure. There is no pooling, so the classifier sees all 5,408 feature values; the dense layer contains almost all the parameters. One convolution and one dense layer keep the operator sequence small. The ten unconstrained outputs are class logits.

## Convolutional Neural Network (`denoising_cnn`)

The denoising CNN predicts clean pixels from noisy images. Every convolution uses stride one, padding one, and a bias.

| Stage | Operation | Output shape | Trainable parameters |
| --- | --- | --- | ---: |
| Input | Noisy grayscale image | `[N, 1, 28, 28]` | 0 |
| Features 1 | Conv2d 1 → 8, 3×3; ReLU | `[N, 8, 28, 28]` | 80 |
| Features 2 | Conv2d 8 → 8, 3×3; ReLU | `[N, 8, 28, 28]` | 584 |
| Output | Conv2d 8 → 1, 3×3 | `[N, 1, 28, 28]` | 73 |
| **Total** | | | **737** |

A convolution has $C_{\mathrm{out}}(C_{\mathrm{in}}K^2+1)$ parameters, including biases. Using the convolution equation above,

$$
h_1=\sigma(\operatorname{Conv}_1(\tilde{x})),\qquad
h_2=\sigma(\operatorname{Conv}_2(h_1)),\qquad
\hat{x}=\operatorname{Conv}_3(h_2).
$$

The trainer ignores digit labels and generates a fresh noisy input for each batch from the clean image $x$:

$$
\epsilon_{n,c,h,w}\sim\mathcal{N}(0,0.25^2),\qquad
\tilde{x}=\operatorname{clip}(x+\epsilon,0,1).
$$

The clean image remains the target. Training minimizes mean squared error over all batch pixels:

$$
\mathcal{L}_{\mathrm{MSE}}=\frac{1}{N\cdot28\cdot28}\sum_{n=1}^{N}\sum_{h=1}^{28}\sum_{w=1}^{28}
(\hat{x}_{n,1,h,w}-x_{n,1,h,w})^2.
$$

**Network choices:** Padding preserves dimensions for direct pixelwise comparison. Three stacked 3×3 convolutions give an interior output pixel a 7×7 receptive field. Two eight-channel hidden layers learn local features without dense layers or pooling. Weight sharing keeps the parameter count small, although filters are evaluated across the image. The final single-channel convolution predicts clean pixels directly; there is no residual addition, final ReLU, sigmoid, or output clipping, so predictions may fall outside `[0, 1]`.

## Train, inspect, and extract a model

Run commands from the repository root. Create and activate an environment, then install [training/requirements.txt](training/requirements.txt):

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r training/requirements.txt
```

On Windows, activate with `.venv\Scripts\activate` in Command Prompt or `.venv\Scripts\Activate.ps1` in PowerShell instead.

Train any of the models with INT8 quantization-aware training (QAT):

```bash
python -m training.train --model mlp --dataset mnist --qat
python -m training.train --model simple_mnist --dataset mnist --qat
python -m training.train --model denoising_cnn --dataset mnist --qat
```

Override defaults with `--batch-size`, `--epochs`, and `--learning-rate`. QAT runs on CPU. Omitting `--qat` trains in floating point and selects MPS, CUDA, or CPU in that priority order, according to availability.

| Mode | Saved state dictionary | ONNX graph |
| --- | --- | --- |
| QAT | `artifacts/<model>_qat.pt` | `artifacts/<model>_int8.onnx` |
| Floating point | `artifacts/<model>.pt` | `artifacts/<model>.onnx` |

The `.pt` files contain `state_dict()` values, not standalone model objects. Export requests ONNX opset 17, names the graph tensors `input` and `output`, and embeds parameters without external data.

After QAT training, for example:

```bash
python -m training.inspect_onnx --model simple_mnist
python -m training.extract --model simple_mnist
```

Substitute `mlp` or `denoising_cnn` for the other models. Both commands read `artifacts/<model>_exports.json`, which records the latest training export and resolves custom `--output-dir` locations. Inspection checks ONNX validity and displays shapes, operators, and parameters for the exported FP32 or QAT model. The positional inspection syntax remains available, for example `python -m training.inspect_onnx simple_mnist_int8`.

Model-based extraction requires a QAT manifest; after floating-point training, rerun training with `--qat` before extracting. Extraction writes `model.json`, parameter `.hex` files, and `operators.txt` into a directory beside the ONNX file with the same stem, normally `artifacts/<model>_int8/`. It also copies JSON, referenced parameter files, and `operators.txt` into `src/test/resources/models/<model>_int8/` by default; add `--skip-test-resources` to disable copying.

To extract compatible quantized ONNX files without a manifest, pass one or more explicit paths instead of `--model`:

```bash
python -m training.extract artifacts/simple_mnist_int8.onnx artifacts/mlp_int8.onnx
```

The extractor expects quantization metadata and floating-point weights feeding `QuantizeLinear`. It validates every graph in the batch before publishing outputs.

The [Makefile](Makefile) offers equivalent QAT commands:

```bash
make train MODEL=simple_mnist DATASET=mnist QAT=1
make inspect MODEL=simple_mnist
make extract MODEL=simple_mnist
```

Its defaults are `MODEL=simple_mnist`, `DATASET=mnist`, and `QAT=1`. `make all` trains and then extracts, including under parallel Make execution, and stops if training fails. It rejects `QAT=0` before training; use `make train QAT=0` for floating-point experiments. To extract explicit paths through Make, use `make extract ONNX_FILES="artifacts/simple_mnist_int8.onnx artifacts/mlp_int8.onnx"`. Hardware generation uses QAT; there is no post-training quantization target or INT4 workflow.

### GAN artifacts

The paired GAN trains both networks and exports only the generator for inference:

```bash
python -m training.train --model gan --dataset mnist --qat
python -m training.extract --model gan
python -m training.inspect_onnx --model gan
```

The default files are `artifacts/gan_checkpoint.pt`, `artifacts/gan_generator_qat.pt`, `artifacts/gan_generator_int8.onnx`, and `artifacts/gan_exports.json`. Extraction writes `artifacts/gan_generator_int8/`; there is no intermediate `artifacts/gan/` directory. The checkpoint includes both networks and optimizers. Floating-point training instead exports `gan_generator.pt` and `gan_generator.onnx` in the same directory. A custom `--output-dir` relocates the checkpoint, weights, ONNX, and extraction directory; the manifest stays in `artifacts/`.

Equivalent Makefile commands are `make all MODEL=gan QAT=1` and `make inspect MODEL=gan`. The Python extractor preserves the generator's Tanh and Reshape nodes, but the Scala model loader does not yet support those node types.

## Quantization mathematics and hardware boundary

The QAT configuration requests signed INT8, per-tensor symmetric quantization for weights and activations, with moving-average min/max observers and QNNPACK backend configuration. A scale is shared across each tensor, and symmetric quantization uses zero-point zero. Fake quantization simulates rounding and clipping during training while parameters remain floating point. Export disables observers to freeze their statistics while leaving fake quantization enabled.

For scale $s>0$ and zero-point $z$, quantization and reconstruction are

$$
q=\operatorname{clip}(\operatorname{round}(x/s)+z,-128,127),\qquad
\hat{x}=s(q-z).
$$

QAT ONNX export represents quantization with QuantizeLinear/DequantizeLinear (QDQ) nodes. The `_int8` filename does not mean that all operations or external inputs are integer tensors. Inspect the graph to confirm its operators and quantization coverage.

[training/extract.py](training/extract.py) uses input and weight scales $s_x,s_w$ to quantize bias and describe accumulation:

$$
s_{\mathrm{acc}}=s_xs_w,\qquad b_q=\operatorname{round}\left(\frac{b}{s_xs_w}\right),\qquad
a=\sum_i(q_{x,i}-z_x)(q_{w,i}-z_w)+b_q.
$$

Biases and accumulator metadata use INT32. For output scale $s_y$, the requantization multiplier is $r=s_xs_w/s_y$, giving the intended conversion

$$
q_y=\operatorname{clip}(\operatorname{round}(ra)+z_y,-128,127).
$$

For fused ReLU, clamp the real output at zero before quantizing, equivalently enforcing a lower bound of $z_y$ on the quantized result. Parameter extraction uses NumPy rounding and writes two's-complement hexadecimal values, one per line.

Hardware graph extraction handles ONNX `Conv`, `Gemm` (mapped to `Linear`), and `Flatten`, and can fuse a directly following ReLU when the layer output has a single consumer. It also preserves LeakyRelu, Sigmoid, Tanh, and static Reshape. Unsupported computation nodes are rejected before output is published. The current [Chisel Top](src/main/scala/Top.scala) is a placeholder. Exported JSON and parameters do not establish end-to-end hardware execution, numerical equivalence, or FPGA resource usage.

## Add a neural network

1. Add an `nn.Module` subclass in [training/models/](training/models/). Its constructor must work without arguments because `get_model(name)` calls the registered class with `()`. Define layers in `__init__` and tensor operations in `forward(self, x)`.
2. Set `task = "classification"` for class logits or `task = "denoising"` for reconstructed images. A new task implements the network-record and training interface in `training/tasks/` and is registered in `training/tasks/__init__.py`.
3. Match the dataset input shape. For MNIST classification, return `[N, 10]` logits; for existing denoising preparation, return the same shape as the clean input. Check that `example_input` passes through the model.
4. Add a unique entry to `MODELS` in `training/models/__init__.py`, such as `"my_mlp": MyMLP`, preserving existing entries. Store the class, not an instance.
5. Train with `python -m training.train --model my_mlp --dataset mnist --qat`, then run `python -m training.inspect_onnx --model my_mlp` and `python -m training.extract --model my_mlp`. Use supported layer patterns for hardware extraction and check their exported representation; training support alone does not imply hardware support.

This minimal extension example illustrates the interface; it is not another built-in model:

```python
class MyMLP(nn.Module):
    task = "classification"

    def __init__(self):
        super().__init__()
        self.hidden = nn.Linear(28 * 28, 32)
        self.relu = nn.ReLU()
        self.output = nn.Linear(32, 10)

    def forward(self, x):
        x = torch.flatten(x, 1)
        return self.output(self.relu(self.hidden(x)))

# Add alongside the existing entries in MODELS:
# "my_mlp": MyMLP,
```

## Add a training set

1. Add a loader in [training/datasets.py](training/datasets.py) accepting `data_dir` and returning `(dataset, example_input)`. Implement loading/downloading and preprocessing there or in the dataset class.
2. Return `(input_tensor, label)` for every dataset item, compatible with default `DataLoader` batching. Classification labels must become integer class indices, normally `torch.int64` of shape `[N]`, within the output class range. For denoising, labels are ignored but must still be collatable; clean inputs become targets and the trainer adds noise itself.
3. Return a float32 `example_input` with batch dimension one and the same sample shape as real inputs. Existing models expect one-channel 28×28 images: convert/resize another image dataset accordingly, or change the model and example shape together. Existing denoising preparation assumes clean images in `[0, 1]` because it clips noisy inputs to that range.
4. Register the function in `DATASETS`, such as `"my_images": get_my_images`, preserving existing entries. Select it with `--dataset my_images` or `DATASET=my_images` in Make.

A loader for locally prepared MNIST-shaped tensors could be:

```python
def get_my_images(data_dir):
    # Expected content: {"images": tensor, "labels": tensor}.
    # images: float32 [M, 1, 28, 28] in [0, 1]
    # labels: int64 [M], digit indices 0 through 9
    tensors = torch.load(data_dir / "my_images.pt", weights_only=True)
    dataset = torch.utils.data.TensorDataset(
        tensors["images"], tensors["labels"]
    )
    example_input = torch.zeros(1, 1, 28, 28, dtype=torch.float32)
    return dataset, example_input

# Add alongside the existing entries in DATASETS:
# "my_images": get_my_images,
```

Then run `python -m training.train --model mlp --dataset my_images --qat`. Use a non-empty dataset with consistent shapes and check one batch's inputs, targets, and outputs before full training. Separate validation/test evaluation requires additional code; dataset registration does not add evaluation automatically.
