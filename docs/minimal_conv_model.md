# Minimal convolution model specification

This document defines the minimal useful model for TopConvMAC (step 2) and
its runnable Python training/export workflow (step 3). The registered model
and dataset are both named tiny_conv; the quantized export is tiny_conv_int8.
Hardware compilation, scheduling, and memory integration are later steps.

## Model definition

```text
Input [1, 1, 4, 4]
    -> Conv2d (one 2x2 kernel and one bias)
    -> Requantize INT32 to INT8
    -> Output [1, 1, 3, 3]
```

Shapes use NCHW order, including batch. This is a small useful integration
example, rather than the mathematically smallest convolution: it exercises
nine overlapping windows and row transitions.

| Property | Required value |
| --- | --- |
| Export batch size | 1 |
| Input channels / output channels | 1 / 1 |
| Input height / width | 4 / 4 |
| Kernel height / width | 2 / 2 |
| Stride | [1, 1] |
| Padding: top, left, bottom, right | [0, 0, 0, 0] |
| Dilation | [1, 1] |
| Groups | 1 |
| Bias | Present, one INT32 value |
| ReLU | Disabled |
| Weight shape / bias shape | [1, 1, 2, 2] / [1] |
| Output height / width | 3 / 3 |

Each output dimension is (4 - 2) / 1 + 1 = 3. There are four weights and one
bias. One output channel fits TopConvMAC's current shared-bias interface.
General models with several output channels require preserving their
individual channel biases when that support is added later.

## Python definition

The registered implementation is [TinyConv](../training/models/tiny_conv.py).
Its structure is shown below; QAT/export supplies its quantization representation.

```python
import torch
from torch import nn


class TinyConv(nn.Module):
    task = 'regression'
    required_dataset = 'tiny_conv'

    def __init__(self):
        super().__init__()
        self.conv = nn.Conv2d(
            in_channels=1,
            out_channels=1,
            kernel_size=2,
            stride=1,
            padding=0,
            dilation=1,
            groups=1,
            bias=True,
        )

    def forward(self, x):
        return self.conv(x)


model = TinyConv()
example_input = torch.zeros(1, 1, 4, 4)
```

There is no Flatten, Linear, pooling, or activation layer. The existing MNIST
classification task is not a matching training task: this model outputs a
3x3 image rather than class logits. The tiny_conv dataset supplies regression
pairs, and training uses mean squared error. This Python definition has
randomly initialized parameters; the fixed values below define a separate
correctness fixture.

## Export and numerical contract

Input, weights, and output are signed INT8. Bias and accumulation are signed
INT32. All zero points are zero. Scales are positive and per-tensor:

```text
accumulatorScale = inputScale * weightScale
biasScale        = accumulatorScale
requantScale     = accumulatorScale / outputScale
```

For the deterministic fixture, inputScale, weightScale, and outputScale are
all 1.0. Accumulator scale, bias scale, and requantization scale are therefore
also 1.0. These are deliberately chosen test values. QAT observers need not
produce these scales or the parameters below. A trained export must retain
its actual values, and its expected output must be recomputed.

The operation is cross-correlation: the kernel is not flipped. TopConvMAC
wraps accumulation and bias addition at 32 bits. Its requantization uses a
Q30 multiplier, adds 2^29, shifts right by 30, and saturates to [-128, 127].
The fixture uses identity requantization and neither overflows nor saturates.

In the existing exporter schema, model.json should describe one Conv node
with the shapes and attributes above, activation set to null, and a
requantization scale of 1.0 for this fixture. It must also contain the normal
input/output metadata, tensor quantization metadata, parameter references,
and parameter-file descriptions. The weight file holds four INT8 values;
the bias file holds one INT32 value.

This is the full model schema used by training.extract and ModelLoader.
config/conv_layers.json is only a convolution configuration table and cannot
replace model.json. ModelLoader expands this exported convolution and its
requantization into ConvNode -> RequantizeNode.

## Deterministic input and expected output

Use these quantized values for the first correctness example:

```text
Input X:                  Weight W:       Bias:
 1   2   3   4            1   0           0
 5   6   7   8            0   1
 9  10  11  12
13  14  15  16
```

Each output adds the top-left and bottom-right values of its 2x2 window:

```text
Y[0, 0] = 1*1 + 2*0 + 5*0 + 6*1 + 0 = 7
Y[0, 1] = 2*1 + 3*0 + 6*0 + 7*1 + 0 = 9

Expected output Y:
 7   9  11
15  17  19
23  25  27
```

Weights use OIHW ordering: output channel, input channel, kernel row, kernel
column. The weight HEX file would hold one INT8 value per line:

```text
01
00
00
01
```

The bias HEX file would hold the single INT32 value 00000000. These are
specified contents, not parameter files created by this step.

## Memory representation for later integration

Activations and results use CHW ordering, with columns varying fastest.
Choose bank 0 for input and bank 1 for output in the first integration test.

| Tensor | Addresses | Values in address order |
| --- | --- | --- |
| Input in bank 0 | 0 through 15 | 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 |
| Weights in separate parameter memory | 0 through 3 | 1, 0, 0, 1 |
| Output in bank 1 | 0 through 8 | 7, 9, 11, 15, 17, 19, 23, 25, 27 |

TopMemory needs 16 words per bank. Its words are 32 bits: input INT8 values
occupy the low eight bits, and output INT8 values are sign-extended into
32-bit words. Output addresses 9 through 15 are unused and unspecified.
RAM is not cleared by reset.

## Step 3: train and export from the active virtual environment

Run these commands in the nn2hl directory, with your (.venv) activated:

```powershell
python -m pip install -r training/requirements.txt
python -m training.train --model tiny_conv --dataset tiny_conv --qat --epochs 20 --batch-size 32 --learning-rate 0.03
python -m training.extract --model tiny_conv
```

The dataset contains 256 deterministic synthetic inputs of shape [1, 4, 4],
with values sampled in [-1, 1). Each target has shape [1, 3, 3] and is the
sum of the top-left and bottom-right pixels of each 2x2 window. It requires
no download. Training learns this mapping using Adam and MSE, with the
existing signed INT8 symmetric QAT configuration. The target kernel is not
copied into the model: initialization and training order are random.

Training prints epoch loss and exports the QAT checkpoint and ONNX model.
Extraction resolves the export manifest, then generates model.json and the
integer parameter files. Expected locations:

```text
artifacts/
  tiny_conv_qat.pt
  tiny_conv_int8.onnx
  tiny_conv_exports.json
  tiny_conv_int8/
    model.json
    operators.txt
    ... weight and bias HEX files referenced by model.json
```

Extraction also copies the model description and referenced parameters into
src/test/resources/models/tiny_conv_int8/. To omit that copy, add
--skip-test-resources to the extraction command.

To inspect the ONNX export:

```powershell
python -m training.inspect_onnx --model tiny_conv
```

For a quick pipeline check, replace the training command with:

```powershell
python -m training.train --model tiny_conv --dataset tiny_conv --qat --epochs 1 --max-batches 2 --batch-size 32
```

This shorter run verifies the workflow, not training convergence. Rerunning
training and extraction replaces this model's generated artifacts. The
fixed identity-scale example earlier in this document is not the expected
output of an arbitrarily trained export; use the exported parameters/scales.

The exported ONNX graph uses floating-point inputs/outputs around
QuantizeLinear/DequantizeLinear nodes. model.json records the signed integer
representations needed by hardware. Learned weights and bias are exported
as INT8 and INT32 respectively, with their actual scales.

The pipeline keeps its QNNPACK graph configuration for fake quantization.
On PyTorch builds without the QNNPACK execution engine, it leaves the
available CPU engine selected; this workflow does not convert the model
to packed quantized CPU operators.

To verify this Python milestone:

```powershell
python -m unittest discover -s tests -p test_tiny_conv.py -v
```

This step ends at model.json and parameter files. It does not generate
NetworkTop, implement the controller, or run the FPGA.

## Step 4: load the exported model into Scala

From the nn2hl directory, run:

```powershell
sbt "runMain model.InspectModel tiny_conv_int8"
```

The Python virtual environment can remain active. This command uses SBT/Java
and calls ModelLoader.load with tiny_conv_int8. It reads:

```text
artifacts/tiny_conv_int8/model.json
artifacts/tiny_conv_int8/conv_weight.hex
artifacts/tiny_conv_int8/conv_bias.hex
```

InspectModel prints the input/output shapes, Scala node sequence, quantization
scales, and decoded integer parameters. It loads the exported files without
retraining or generating hardware. SBT still compiles the project sources
before running the command.

Check these structural results:

```text
Loaded model: tiny_conv_int8
Input shape: [1, 1, 4, 4]
Output shape: [1, 1, 3, 3]
Graph: Conv -> Requantize
Weight shape: [1, 1, 2, 2], signed INT8, four values
Bias shape: [1], signed INT32, one value
```

The JSON has one Conv node with requantization metadata. ModelLoader expands
this into two Scala nodes: the convolution produces an INT32 accumulator
tensor, and Requantize produces the signed INT8 output tensor.

HEX values are stored as two's complement. For example, FD in an INT8 weight
file means -3, and FFFFFFD1 in an INT32 bias file means -47. These examples
describe encoding; values can change when the model is retrained.

The scale relationships to check are:

```text
accumulatorScale = inputScale * weightScale
biasScale = accumulatorScale
requantScale = accumulatorScale / outputScale
```

Run the focused loader checks with:

```powershell
sbt "testOnly model.TinyConvModelLoaderTest"
```

These checks validate the tensor shapes and node connections, signed parameter
decoding, OIHW indexing, zero points and scale relationships. Temporary copies
also check signed INT8/INT32 boundaries and rejection of a truncated weight
file. The tests do not hardcode learned weights and do not retrain the model.
If artifacts are missing, run the step 3 training and extraction commands first.

At this point Scala holds a QuantizedModel containing graph metadata and
integer parameter vectors. Compiling that description into an execution
schedule remains step 5.
