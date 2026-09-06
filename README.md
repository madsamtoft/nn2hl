# Modular Hardware Generation from Neural Network Models
#### Contributors
- Mads A. Pedersen
- Victor Z. Ding

### Technical Specification

Vivado Specifcation for FPGA: 
Family: Artix 7, Package: fbv484, 

#### Mads (AI lige nu)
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

## Reference Neural Networks
- Tiny MLP - initial small test network for hardware implementation
- Simple MNIST CNN
- 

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

Run training with:
```bash
python training/train_mnist.py
```

Inspect Model with
```bash
python training/inspect_onnx.py
```

## Quantization
Pythorch: INT8 Quantization-Aware Training

ONNX: Quantize-Dequantize

Can also choose (INT8 PTQ, INT4 PTQ)

ONNX is useful for creating the graph representation of a Neural Network

Use QNNPACK as quantization engine as it resembles the desired chisel format