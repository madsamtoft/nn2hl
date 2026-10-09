# Model operator notes

These lists describe model operations, not guaranteed end-to-end hardware support. See [architecture](../docs/architecture.md) for the extraction/Scala boundary; extracted quantization also introduces requantization stages. GAN below refers to the exported generator.

### Simple MNIST
- Conv
- Flatten
- Linear
- ReLU

### MNIST
- Conv
- Flatten
- Linear
- MaxPool
- ReLU
- Softmax

### MLP
- Flatten
- Linear
- ReLU

### Denoising CNN
- Conv
- ReLU

### GAN
- Linear
- ReLU
- Reshape
- Tanh

### Small ResNet
- Conv
- ReLU
- Add (unsupported by the Scala loader; residual branches also exceed current execution constraints)
- Flatten
- Linear
