# Development roadmap

## Current status

- MNIST, simple-MNIST, MLP and GAN verified on FPGA at P=1/2/4.
- P=8 works in previous MNIST simulations, but timing does not close at 100 MHz.
- P=1 remains the default.
- Parameter ROM banking is implemented (4096-word partitions).
- Denoising CNN verification still needs to be checked.

## TODO

### Verification
- [ ] Extend ONNX vs integer comparisons to more models and inputs.
- [ ] Test Softmax with multidimensional inputs.
- [ ] Verify quantization and layout combinations at P=2/4.
- [ ] Check denoising CNN status and finish missing verification.
- [ ] Collect comparable P=1/2/4 performance results.

### Hardware
- [ ] Investigate activation memory padding and BRAM utilization.
- [ ] Check whether small parameter ROMs should use distributed memory.
- [ ] Investigate unexpected FF usage in P=2 Linear.
- [ ] Review address selection logic and potential optimizations.
- [ ] Remove obsolete flags and unused hardware.
- [ ] Add a clock-cycle status register to measure cycles from when the input vector is ready until the output is ready.

### Parallelism
- [ ] Verify P=8 for all supported models.
- [ ] Investigate P=8 critical paths and timing failures.
- [ ] Consider optional pipelining for P>8.

### FPGA and CI
- [ ] Make performance comparisons reproducible.
- [ ] Collect synthesis, implementation and timing reports.
- [ ] Verify hosted CI from a clean environment.
- [ ] Improve diagnostic logging across failed Vivado runs.

### Additional features
- [ ] Move input quantization into hardware.
- [ ] Investigate automatic preprocessing based on model requirements.

## Completed

- [x] P=1/2/4 parallel execution and physical FPGA verification.
- [x] Model and operator verification with strict reference checks.
- [x] Protocol stress tests, including stalls and reset.
- [x] Model/reference provenance validation.
- [x] UART verification and Makefile automation.
- [x] Parameter ROM banking to avoid BRAM cascades.
- [x] Basic Vivado failure reporting and build validation.