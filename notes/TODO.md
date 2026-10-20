<!-- START: USER-MANAGED TODOs — DO NOT MODIFY -->

# Self-added TODO
- How is padding handled for Memory, does it compute automatically, etc?
- Ensure P=8 on any model as baseline
- Add -pipeline flag which pipelines critical paths to make P>8 possible at the cost some clock cycles (pipeline mux addressing if that is the t_crit)
- Optimize UART testing with make, so that the flow is easy for any platform without having to remember commands
- Currently the quantization of data should be done before being input to the fpga, this should be moved to the model, so that data can just be sent as-is (as if normal model), like images, etc, to reduce the precomputation of inputs. Can be done with a 256 value lookup table (cheap)
- Remove flags that aren't important for the new parallelism (some flags for reshape, etc.)
- Add a clock cycle status register that starts when the vector is ready and stops when the output is ready
<!-- END: USER-MANAGED TODOs -->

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