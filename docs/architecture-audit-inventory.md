# Architecture audit inventory — 2026-10-17

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](fpga.md) and [verification history](fpga-verification-history.md).

Starting working tree at `c38794d98f9e651cc0e38df8aa1ee67001e73b51`, including the existing uncommitted clock-layer work. This is a baseline inventory, so files subsequently removed remain listed. Ignored build output is excluded.

## Production Scala

| File under `src/main/scala/` | Declarations |
| --- | --- |
| `config/HardwareConfig.scala` | `NumericalPrecision`, `HardwareConfig` |
| `config/Verification.scala` | `Verification` |
| `control/AccessPattern.scala` | `AccessPattern`, `Sequential`, `Window`, `PoolWindow` |
| `control/ConvLaneTraversal.scala` | `ConvLaneTraversal` |
| `control/LaneTraversal.scala` | `LaneTraversal` |
| `control/PoolControl.scala` | `PoolControl` |
| `control/ReadLayout.scala` | `StorageLayout`, `ReadLayout` |
| `control/SequentialTraversal.scala` | `TraversalRequest`, `TraversalIO`, `TraversalMath`, `SequentialTraversal` |
| `control/WindowControl.scala` | `WindowLimits`, `WindowGeometryConfig`, `WindowTraversalBounds`, `WindowAddressSteps`, `WindowOutputConfig`, `WindowConfig`, `WindowOutputPort`, `WindowControlIO`, `WindowControl` |
| `control/WindowTraversal.scala` |  |
| `fpga/ClockGenerator.scala` | `ClockGenerator` |
| `fpga/TensorUartBridge.scala` | `BytesToTensor`, `TensorToBytes`, `TensorUartBridge` |
| `fpga/Uart.scala` | `UartTiming`, `UartRx`, `UartTx` |
| `generator/BankedExecutionStage.scala` | `BankedExecutionStage`, `LaneWaitTraffic` |
| `generator/BankedModelExecutor.scala` | `ParallelExecutionMetrics`, `BankedModelExecutor` |
| `generator/BankedReadDispatcher.scala` | `BankedReadDispatcher` |
| `generator/ConvParameterBanks.scala` | `ConvParameterBanks`, `ConvParameterTraffic`, `ConvParameterDelivery` |
| `generator/ExecutionPlan.scala` | `TensorLayout`, `PlannedNode`, `StagePlan`, `ExecutionPlan` |
| `generator/ExecutionStage.scala` | `ExecutionStage` |
| `generator/HardwareTensor.scala` | `HardwareTensor`, `StreamTensor`, `MemoryTensor`, `TraversalTensor` |
| `generator/LaneWork.scala` | `LaneWork`, `LaneOutput`, `LaneOutstanding`, `LaneCompletion` |
| `generator/LinearParameterBanks.scala` | `LinearLane`, `LinearParameterBanks`, `LaneLinear` |
| `generator/MemoryHandler.scala` | `MemoryHandler` |
| `generator/ModelExecutor.scala` | `ModelExecutor` |
| `generator/NodeBuilder.scala` | `NodeBuilder` |
| `generator/NodeSemantics.scala` | `OperatorCapability`, `NodeSemantics` |
| `generator/ParameterFeeders.scala` | `StoredConv`, `StoredLinear` |
| `generator/StageMeasurements.scala` | `StageMeasurements` |
| `interfaces/Interfaces.scala` | `StreamPort`, `TensorBeat`, `TensorStreamPort`, `TensorStreamIO`, `TensorReadPort`, `TensorMemoryIO`, `ActivationLoadPort`, `ActivationWriteConfig`, `ActivationWritePort`, `ActivationReadPort`, `ActivationMemoryStatus`, `ExecutionControl`, `ExecutionStatus`, `ModelExecutionIO`, `TraversalBeat`, `TraversalStreamPort`, `TraversalOperatorIO`, `ScalarParameterResponse`, `LinearParameterProgress`, `MemoryOperatorIO`, `TensorUartByte`, `StreamChecks` |
| `memory/ActivationBank.scala` | `ActivationBank`, `ActivationBanking` |
| `memory/BankedActivationIO.scala` | `BankedReadRequest`, `BankedReadResponse`, `BankedWriteRequest`, `BankedActivationIO` |
| `memory/BankedActivationMemory.scala` | `BankedActivationMemory` |
| `memory/BankedScalarReadAdapter.scala` | `BankedScalarReadAdapter` |
| `memory/DualPortRAM.scala` | `DualPortRAM` |
| `memory/ParameterMemory.scala` | `ParameterMemory` |
| `memory/RamTdpWf.scala` | `RamTdpWf` |
| `memory/TensorMemory.scala` | `TensorMemory` |
| `memory/TensorReader.scala` | `TensorReader` |
| `model/ModelInference.scala` | `ModelInference` |
| `model/ModelLoader.scala` | `ModelLoader` |
| `model/ModelMetadata.scala` | `ParameterFormat`, `ModelPort`, `QuantizationParams`, `QuantizedTensorSpec`, `ParameterSpec`, `AccumulatorSpec`, `RequantizationParams` |
| `model/ModelNode.scala` | `ConvAttributes`, `FlattenAttributes`, `LinearAttributes`, `MaxPoolAttributes`, `SoftmaxAttributes`, `ModelNode`, `ConvNode`, `FlattenNode`, `LinearNode`, `MaxPoolNode`, `ReLUNode`, `RequantizeNode`, `ReshapeNode`, `SoftmaxNode`, `TanhNode` |
| `model/ParameterData.scala` | `ParameterData` |
| `model/QuantizedModel.scala` | `QuantizedModel` |
| `operators/Conv.scala` | `Conv` |
| `operators/Flatten.scala` | `Flatten` |
| `operators/Linear.scala` | `Linear` |
| `operators/MaxPool.scala` | `MaxPool` |
| `operators/ReLU.scala` | `ReLU` |
| `operators/Requantize.scala` | `Requantize` |
| `operators/Reshape.scala` | `Reshape` |
| `operators/Softmax.scala` | `Softmax` |
| `operators/Tanh.scala` | `Tanh` |
| `operators/common/DivideRoundEven.scala` | `DivideRoundEven` |
| `operators/common/MAC.scala` | `MAC` |
| `operators/common/QuantizedMath.scala` | `QuantizedMath` |
| `stream/TensorStream.scala` | `TensorStream` |
| `top/FPGATop.scala` | `FPGATop` |
| `top/ModelTop.scala` | `ModelTop` |
| `top/ShengtengProTop.scala` | `ShengtengProTop` |
| `top/UartHeartbeatTop.scala` | `UartHeartbeatTop` |

## Scala test sources

The compiled discovery result matches `ci/scala-suites.json`: 41 unit/integration suites and three model-dependent suites. Helpers are compiled intentionally and are not themselves suites. Some generator-directory suites declare `package model`; use the qualified names below.

| File under `src/test/scala/` | Discovered suite / helper |
| --- | --- |
| `controller/ConvChannelAddressSpec.scala` | `controller.ConvChannelAddressSpec` |
| `controller/LaneTraversalSpec.scala` | `controller.LaneTraversalSpec` |
| `controller/LayerMemorySpec.scala` | `controller.LayerMemorySpec` |
| `controller/PoolAddressSpec.scala` | `controller.PoolAddressSpec` |
| `controller/ReadLayoutSpec.scala` | `controller.ReadLayoutSpec` |
| `controller/SharedWindowControlSpec.scala` | `controller.SharedWindowControlSpec` |
| `controller/WindowControlSpec.scala` | `controller.WindowControlSpec` |
| `fpga/Uart50MHzSpec.scala` | `fpga.Uart50MHzSpec` |
| `generator/BankedReadDispatcherSpec.scala` | `generator.BankedReadDispatcherSpec` |
| `generator/DirectMemoryReadSpec.scala` | `generator.DirectMemoryReadSpec` |
| `generator/ExecutionPlanSpec.scala` | `generator.ExecutionPlanSpec` |
| `generator/MemoryHandlerOperatorsSpec.scala` | `model.MemoryHandlerOperatorsSpec` |
| `generator/MemoryHandlerSpec.scala` | `generator.MemoryHandlerSpec` |
| `generator/ModelReferenceTest.scala` | `generator.ModelReferenceTest` |
| `generator/NodeTop.scala` | Helper/harness, consumed by suites |
| `generator/ParallelConvSpec.scala` | `model.ParallelConvSpec` |
| `generator/ParallelExecutionSpec.scala` | `model.ParallelExecutionSpec` |
| `generator/ParallelLinearSpec.scala` | `model.ParallelLinearSpec` |
| `generator/SequentialExecutionSpec.scala` | `model.SequentialExecutionSpec` |
| `generator/SharedConvSpec.scala` | `generator.SharedConvSpec` |
| `generator/StoredConvSpec.scala` | `generator.StoredConvSpec` |
| `memory/BankedActivationMemorySpec.scala` | `memory.BankedActivationMemorySpec` |
| `memory/TensorMemoryTest.scala` | `memory.TensorMemoryTest` |
| `model/ModelLoaderTest.scala` | `model.ModelLoaderTest` |
| `model/NodeReferenceModel.scala` | Helper/harness, consumed by suites |
| `model/QuantizationTransitionSpec.scala` | `model.QuantizationTransitionSpec` |
| `model/TensorViewSpec.scala` | `model.TensorViewSpec` |
| `operators/ConvSerialSpec.scala` | `operators.ConvSerialSpec` |
| `operators/ConvTest.scala` | `operators.ConvTest` |
| `operators/ConvThroughputSpec.scala` | `operators.ConvThroughputSpec` |
| `operators/FlattenTest.scala` | `operators.FlattenTest` |
| `operators/LinearTest.scala` | `operators.LinearTest` |
| `operators/MaxPoolTest.scala` | `operators.MaxPoolTest` |
| `operators/MemoryHarness.scala` | Helper/harness, consumed by suites |
| `operators/ParameterAddressSpec.scala` | `operators.ParameterAddressSpec` |
| `operators/ReLUTest.scala` | `operators.ReLUTest` |
| `operators/RequantizeTest.scala` | `operators.RequantizeTest` |
| `operators/ReshapeTest.scala` | `operators.ReshapeTest` |
| `operators/SoftmaxTest.scala` | `operators.SoftmaxTest` |
| `operators/TanhTest.scala` | `operators.TanhTest` |
| `operators/common/DivideRoundEvenSpec.scala` | `operators.common.DivideRoundEvenSpec` |
| `operators/common/MACTest.scala` | `operators.common.MACTest` |
| `testutil/HandlerHarness.scala` | Helper/harness, consumed by suites |
| `testutil/RandomTestUtils.scala` | Helper/harness, consumed by suites |
| `testutil/ReferenceSourceSpec.scala` | `testutil.ReferenceSourceSpec` |
| `testutil/ReferenceUtils.scala` | Helper/harness, consumed by suites |
| `testutil/SimulationBackend.scala` | Helper/harness, consumed by suites |
| `testutil/SimulationBackendSpec.scala` | `testutil.SimulationBackendSpec` |
| `testutil/TensorTransferSpec.scala` | `testutil.TensorTransferSpec` |
| `testutil/TestUtils.scala` | Helper/harness, consumed by suites |
| `testutil/WindowConfigPokes.scala` | Helper/harness, consumed by suites |
| `top/ModelTopTest.scala` | `top.ModelTopTest` |
| `top/UartHeartbeatSpec.scala` | `top.UartHeartbeatSpec` |

## Python sources

Includes package initializers, compatibility entry points, benchmarks and physical diagnostics. Python discovery covers `tests/test_*.py` and `verification/test_*.py`: 12 modules, 95 cases.

| Directory | Files |
| --- | --- |
| `ci` | `__init__.py`, `check_references.py`, `generate_models.py`, `run_python.py`, `run_scala.py` |
| `extract` | `__init__.py`, `__main__.py`, `cli.py`, `graph.py`, `inspect.py`, `parameters.py`, `paths.py`, `pipeline.py`, `quantization.py`, `serialization.py` |
| `extract/operators` | `__init__.py`, `activations.py`, `context.py`, `elementwise.py`, `layers.py`, `pooling.py`, `shapes.py` |
| `scripts` | `fpga_rom_audit.py`, `fpga_uart.py`, `fpga_uart_capture.py`, `fpga_uart_listen.py`, `fpga_uart_sim.py` |
| `tests` | `test_ci.py`, `test_export_manifest.py`, `test_extraction.py`, `test_fpga_diagnostics.py`, `test_fpga_uart_listen.py`, `test_inspection.py`, `test_makefile.py`, `test_training_tasks.py`, `test_uart_heartbeat_makefile.py` |
| `training` | `__init__.py`, `datasets.py`, `export.py`, `extract.py`, `inspect_onnx.py`, `quantization.py`, `train.py` |
| `training/models` | `__init__.py`, `denoising_cnn.py`, `gan.py`, `mlp.py`, `mnist.py`, `simple_mnist.py`, `small_resnet.py` |
| `training/tasks` | `__init__.py`, `gan.py`, `standard.py` |
| `verification` | `generate_reference.py`, `test_generate_reference.py`, `test_quantization_transitions.py`, `test_reference_provenance.py` |
| `verification/benchmarks` | `parallel_conv.py`, `parallel_linear.py` |
| `verification/reference` | `__init__.py`, `graph.py`, `io.py`, `onnx_reference.py`, `operators.py`, `provenance.py` |

## Make entry points and targets

| File | Explicit targets |
| --- | --- |
| `Makefile` | `all`, `train-onnx`, `reference`, `train`, `extract`, `inspect`, `reference-only`, `compile-model`, `test-model`, `test-nodes`, `test-operators`, `test`, `test-all`, `check-model`, `test-single`, `verify`, `verify-model`, `verify-nodes`, `coverage`, `ensure-dependencies`, `help`, `clean`, `clean-all` |
| `config.mk` | Shared configuration (no targets) |
| `extract/Makefile` | `extract`, `inspect`, `help` |
| `training/Makefile` | `train`, `ensure-dependencies`, `help` |
| `vivado/Makefile` | `project`, `synth`, `build`, `clock-sim`, `program`, `reports`, `gui`, `clean` |
| `vivado/config.mk` | Shared configuration (no targets) |
| `vivado/targets.mk` | `fpga-project`, `fpga-synth`, `fpga-build`, `fpga-clock-sim`, `fpga-program`, `fpga-program-only`, `fpga-reports`, `fpga-clean`, `fpga-gui`, `fpga-uart-heartbeat` |

## FPGA source, Tcl and constraints

| Directory | Files |
| --- | --- |
| `.agents/skills/vivado-impl/examples/ug906/TIMING-201/after` | `single_sdp_ram.sv` |
| `.agents/skills/vivado-impl/examples/ug906/TIMING-201/before` | `single_sdp_ram.sv` |
| `.agents/skills/vivado-impl/examples/ug906/TIMING-202/after` | `wide_mulitplier.sv` |
| `.agents/skills/vivado-impl/examples/ug906/TIMING-202/before` | `wide_mulitplier.sv` |
| `.agents/skills/vivado-impl/examples/ug906/UTIL-203/after` | `sp_rom.sv` |
| `.agents/skills/vivado-impl/examples/ug906/UTIL-203/before` | `sp_rom.v` |
| `.agents/skills/vivado-synth/examples` | `asym_ram_sdp_read_wider.v`, `asym_ram_sdp_write_wider.v`, `asym_ram_tdp_read_first.v`, `asym_ram_tdp_write_first.v`, `black_box_1.v`, `bytewrite_ram_1b.v`, `bytewrite_tdp_ram_nc.v`, `bytewrite_tdp_ram_readfirst2.v`, `bytewrite_tdp_ram_rf.v`, `bytewrite_tdp_ram_wf.v`, `cmacc.v`, `cmult.v`, `convergentRoundingEven.v`, `convergentRoundingOdd.v`, `dynamic_shift_registers_1.v`, `dynpreaddmultadd.v`, `finish_ignored_1.v`, `finish_supported_1.v`, `fsm_1.v`, `functions_1.v`, `functions_constant.v`, `latches.v`, `macc.v`, `mult_unsigned.v`, `parameter_1.v`, `parameter_generate_for_1.v`, `presubmult.v`, `procedure_package_1.v`, `rams_dist.v`, `rams_init_file.v`, `rams_pipeline.v`, `rams_sdp_3d.sv`, `rams_sdp_struct.sv`, `rams_sp_3d.sv`, `rams_sp_nc.v`, `rams_sp_rf.v`, `rams_sp_rf_rst.v`, `rams_sp_rom.v`, `rams_sp_rom_1.v`, `rams_sp_struct.sv`, `rams_sp_wf.v`, `rams_tdp_3d.sv`, `rams_tdp_rf_rf.v`, `rams_tdp_struct.sv`, `registers_1.v`, `sfir_even_symmetric_systolic_top.v`, `sfir_shifter.v`, `shift_registers_0.v`, `shift_registers_1.v`, `simple_dual_one_clock.v`, `simple_dual_two_clocks.v`, `squarediffmacc.v`, `squarediffmult.v`, `tasks_1.v`, `top.v`, `tristates_1.v`, `tristates_2.v`, `xilinx_ultraram_single_port_no_change.v`, `xilinx_ultraram_single_port_read_first.v`, `xilinx_ultraram_single_port_write_first.v`, `xor_top.v` |
| `scripts` | `fpga_uart_tb.sv` |
| `src/main/resources` | `FpgaClockGenerator.v`, `ParameterMemory.v`, `RamTdpWf.v` |
| `vivado/boards/shengteng_pro` | `board.xdc` |
| `vivado/clocking` | `async_io.tcl` |
| `vivado/constraints` | `artix7_200t_mini.xdc` |
| `vivado/docker` | `Dockerfile.runtime`, `udev_stub.c`, `vivado-docker` |
| `vivado/scripts` | `build.tcl`, `clock_ip.tcl`, `clock_sim.tcl`, `collect_messages.sh`, `common.tcl`, `flow.tcl`, `program.tcl`, `project.tcl` |
| `vivado/sim` | `clock_board_tb.sv` |

The existing `vivado/build/clock_validation/` diagnostics, reports, checkpoints and generated Clocking Wizard IP are ignored evidence, not additional repository source. Both XDC profiles and the native 50 MHz heartbeat are retained.
