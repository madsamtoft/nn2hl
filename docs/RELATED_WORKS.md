# Taalas HC1
URL: [Taalas Products](https://taalas.com/products/)

Taalas proposes a model-specific inference ASIC architecture in which trained model parameters and computation are integrated on the same silicon. Its first implementation hard-wires a quantized Llama 3.1 8B model using mixed 3-bit and 6-bit parameters and reports 16,960 generated tokens per second per user. The architecture avoids external HBM and several associated packaging and cooling requirements, but the publication does not disclose sufficient physical-design, power, cost, or model-quality measurements for an independent technical evaluation.

# DeepBurning
URL: [DeepBurning](https://ieeexplore.ieee.org/document/7544251)

DeepBurning is a hardware/software co-generation framework that converts Caffe-compatible neural-network descriptions into customized RTL accelerators for FPGA or early ASIC implementation. Its NN-Gen hardware generator selects parameterized components from an extensible RTL library, while an integrated compiler generates network-folding schedules, memory layouts, address-generation units and runtime control. The framework supports convolutional, fully connected, recurrent, pooling, normalization, dropout, classification and activation operations, and adapts the accelerator to user-defined area and power constraints through temporal and spatial folding. On a 100 MHz Xilinx Zynq-7045 platform, the generated accelerators achieved up to 4.7× speedup and more than 90% average energy savings relative to execution on a 2.4 GHz Xeon CPU, with approximately 1.5% average accuracy variation. Compared with manually designed accelerators, DeepBurning generally introduces additional LUT and register overhead but provides automated generation across a broader family of neural-network models.

# VANNGen
URL: [VANNGen](https://ieeexplore.ieee.org/document/1592495)

VANNGen is a template-based CAD tool that generates synthesizable VHDL implementations of multilayer perceptron neural networks for Xilinx and Altera FPGAs. The tool separates the generated design into reusable multiplier, activation-function, neuron and network-level components and allows the designer to configure network topology, trained weights, fixed-point representation and selected hardware implementations. Its demonstrated 1:2:1 MLP uses serial multipliers and lookup-table activation functions and reaches reported maximum frequencies of 88.794 MHz on a Virtex-2 Pro and 100.523 MHz on a Spartan-3. The approach supports iterative exploration of area, timing and numerical precision, but the evaluated version relies on externally trained networks, text/XML configuration and manually selected architectural options rather than fully automatic conversion from contemporary trained-model formats.

# hls4ml
URL: [hls4ml](https://fastmachinelearning.org/hls4ml/)

# An Automated Workflow for Generation of Neural Networks for Embedded FPGAs on IoT
URL: [Paper](https://ieeexplore.ieee.org/document/10070324)

# AutoAI2C
URL: [AutoAI2C](https://ieeexplore.ieee.org/document/10508183)

AutoAI2C is an automated DNN accelerator-generation framework targeting FPGA and ASIC implementation. It represents accelerator designs as object-oriented directed graphs containing configurable computation, memory and datapath IPs and uses this representation to jointly explore accelerator architecture, numerical precision, memory hierarchy, dataflow and model-to-hardware mapping. Its Chip Predictor estimates energy, latency and resource consumption using both analytical models and fine-grained runtime simulation, while its Chip Builder applies two-stage design-space exploration and evolutionary search to select and optimize accelerator candidates. For FPGA targets, the framework generates HLS source, weight binaries, deployment software and a bitstream through Vivado; for ASIC targets, it generates synthesizable RTL, testbenches, weight binaries and memory specifications. On a 200 MHz ZC706 FPGA, AutoAI2C reports 30.79 FPS for VGG16 and 375.17 FPS for AlexNet, representing up to 2.12× higher throughput than the compared FPGA designs. The framework emphasizes automatic architecture optimization rather than direct, readable neural-network-to-HDL translation, making it an important but architecturally broader related work for a modular hardware-generation toolchain.

# Chisel4ml
URL: [Chisel4ml](https://www.mdpi.com/2079-9292/14/5/849)

Generates highly parallel, direct-logic implementations of deeply quantized neural networks. Python frontend with Scala/Chisel backend. Supports arbitrary quantization widths and several quantization granularities.