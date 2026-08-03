# Modular Hardware Generation from Neural Network Models
#### Contributors
- Mads A. Pedersen
- Victor Z. Ding

### Technical Specification
#### Mads (AI lige nu)
The technical work will focus on developing a modular toolchain for generating synthesizable hardware descriptions from trained convolutional neural network models. The initial implementation will target relatively small networks for applications such as MNIST digit classification and image denoising. The trained model structure, weights and biases will be extracted from a software framework and converted into configurable hardware modules for convolution, accumulation and activation functions. All computations will use integer or fixed-point arithmetic rather than floating-point operations to reduce hardware complexity and resource usage. The generated design will be verified through simulation and evaluated in terms of functional correctness, resource utilization and inference performance on an FPGA.

