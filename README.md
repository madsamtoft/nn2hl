# Modular Hardware Generation from Neural Network Models
#### Contributors
- Mads A. Pedersen
- Victor Z. Ding

### Technical Specification

Vivado Specifcation for FPGA: 
Family: Artix 7, Package: fbv484, 

The technical work will focus on developing a modular toolchain 
for generating synthesizable hardware descriptions from trained convolutional neural network models. 
The initial implementation will target relatively small networks for applications such as 
MNIST digit classification and image denoising. The trained model structure, 
weights and biases will be extracted from a software framework and converted into configurable 
hardware modules for convolution, accumulation and activation functions. 
All computations will use integer or fixed-point arithmetic rather than floating-point 
operations to reduce hardware complexity and resource usage. The generated design will be 
verified through simulation and evaluated in terms of functional correctness, 
resource utilization and inference performance on an FPGA.



## Environment
#### Python
From the repository root:
```bash
python3 -m venv .venv
```

On macOS/Linux:
```bash
source .venv/bin/activate
```

Then:
```bash
pip install -r training/requirements.txt
```

Train and extract a quantized model with:
```bash
python -m training.train --model simple_mnist --dataset mnist --qat
python -m training.extract --model simple_mnist
```

Inspect the exported ONNX model with:
```bash
python -m training.inspect_onnx --model simple_mnist
```

The equivalent Makefile workflow is `make all MODEL=simple_mnist QAT=1`, followed by `make inspect MODEL=simple_mnist`. `make all` runs training before extraction and requires QAT. For floating-point experiments, use `make train QAT=0` or omit `--qat` from the Python training command; inspection selects the actual export from the latest training manifest.

For GAN training, inspection, and extraction, use `--model gan` or `MODEL=gan`. All models default to `artifacts/`, so GAN extraction writes `artifacts/gan_generator_int8/`. Training accepts `--output-dir` for a custom location, which inspection and extraction resolve through the export manifest. The Python extractor preserves the generator's Tanh and Reshape nodes, which the Scala model loader does not yet support. See [MODELS.md](notes/MODELS.md#train-inspect-and-extract-a-model) for commands and artifact details.

## Quantization
Hardware generation uses PyTorch INT8 quantization-aware training (QAT) with the QNNPACK backend configuration. ONNX export represents quantization with QuantizeLinear/DequantizeLinear nodes, which the extractor uses to produce graph metadata and integer parameters. The workflow does not provide post-training quantization or INT4 generation.

## Hardware generator
The current hardware generator supports signed INT8 activations and weights with INT32 bias and accumulation.
