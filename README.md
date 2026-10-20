# nn2hl

nn2hl generates reusable FPGA hardware from quantized PyTorch/ONNX neural
networks. Python prepares model data; Scala/Chisel constructs the supported
operators, execution schedule and tensor memories; Verilator checks functional
behavior; Vivado builds the physical design.

The bachelor thesis project targets the **EmbedFire Shengteng Mini**
(Artix-7 XC7A200T, `xc7a200tfbv484-2`): a 50 MHz input drives the existing PLL's
100 MHz internal clock. Inference uses signed INT8 activations/weights and
INT32 accumulation/bias. Current execution requires batch size 1 and a single
tensor chain; P=1 is the default, with P=2/4 banked scalar execution and a scalar
Softmax fallback. See [architecture and supported operators](docs/architecture.md).

Contributors: Mads A. Pedersen and Victor Z. Ding.

## Setup

Install GNU Make/Bash, Python, Java 17, sbt and Verilator 5.044 using the
[requirements guide](docs/requirements.md). Vivado 2026.1 and a programmer are
needed only for FPGA work. From a clean checkout, run from the repository root:

```bash
python3 -m venv .venv
source .venv/bin/activate
make ensure-dependencies
```

Use the selected environment for every command; override `PYTHON` if needed.
Platform setup is in that guide. The full Python suite additionally requires
its CI/test dependency setup.

## Prepare and verify a model

```bash
# Trains with QAT, exports ONNX, extracts JSON/HEX, generates references.
make reference MODEL=mnist REFERENCE_SEED=42

# Consume the saved artifacts and references without retraining.
make test-model MODEL=mnist PARALLELISM=1
make test-nodes MODEL=mnist PARALLELISM=1

# Standalone development checks.
sbt compile
make test-operators
python3 -B -m ci.run_python
```

`make train-onnx MODEL=mnist` stops after extraction. `make reference-only`
generates references from existing artifacts and can replace that source's saved
dataset: preserve trusted/failing data before running it. `test-model` and
`test-nodes` compare exactly and require strict provenance by default.
See [training and artifact names](docs/training.md) and [testing and references](docs/testing.md).

The configured models are `simple_mnist`, `mnist`, `mlp`, `denoising_cnn` and
`gan` (the exported generator). Training/extraction support does not guarantee
hardware compatibility, FPGA capacity or timing closure.

## FPGA operation

For Ubuntu WSL2 with Windows Vivado 2026.1, use the
[step-by-step WSL2 workflow](docs/WSL2_VIVADO_WORKFLOW.md).

The Mini board top, PLL and pin constraints are selected automatically:

```bash
make fpga-build MODEL=mnist PARALLELISM=1
make fpga-build fpga-project-check MODEL=mnist PARALLELISM=4
# Native graphical Vivado: make fpga-build fpga-gui MODEL=mnist PARALLELISM=4
make fpga-program-only MODEL=mnist PARALLELISM=1
make verify-uart MODEL=mnist PARALLELISM=1
```

Programming changes FPGA SRAM. Standalone `verify-uart` checks the already
programmed image without reprogramming; it cannot read back the image identity.
UART autodetection requires exactly one CH340 `1A86:7523`; use
`UART_PORT=/dev/cu.usbserial-140` to override the currently enumerated device.

The consolidated automation provides these explicit build/program/verify flows:

```bash
make fpga-verify MODEL=mnist PARALLELISM=1
make fpga-sweep MODELS="simple_mnist mnist mlp gan" PARALLELISMS="1 2 4"
```

They use trusted references, isolate configurations, bound recovery and record
failures in Markdown/JSON/CSV under `build/fpga-verification/`. Sweeps continue
after configuration failures and return a nonzero status if any fail.

Physical integer-exact inference has been demonstrated for `simple_mnist_int8`
and `mnist_int8`, including MNIST P=4. **The persistent project flow has a fresh MNIST P=4 Vivado 2026.1 build
and independent headless project validation. GUI visual testing and a physical
end-to-end run of the refactored automation remain pending.** Use the [FPGA guide](docs/fpga.md) for the small smoke test,
clock/reset contract, programming, reports and evidence limits before a sweep.

## Complete build reset

`make clean` deletes **all generated models and references**, Chisel RTL and
parameter partitions, Scala/simulator outputs, Vivado projects/IP/checkpoints/
bitstreams and physical verification reports, across every model and parallelism.
It preserves sources, tracked fixtures, README files, configuration (including
`vivado/local.mk`), constraints, tools, virtual environments and downloaded data.
`make clean-all` also removes downloaded data. `make fpga-clean` removes only the
selected marked Vivado build tree; it preserves models, references and campaigns.

```bash
# Deliberately discard every generated model, reference and build result.
make clean

# Train/export/extract missing models, generate references, elaborate, build,
# program SRAM and verify each configuration. Requires the board and tools.
make fpga-sweep \
  MODELS="simple_mnist mnist gan" \
  PARALLELISMS="1 2 4"
```

Normal builds keep their existing content-based reuse. `verify-uart` remains
read-only. See the [cleanup ownership and exclusions](docs/development.md#cleanup-ownership)
before resetting valuable generated evidence. Preview with `make -n clean` or
`python3 -B scripts/clean.py --preview`.

## Documentation

[Documentation index](docs/README.md) links the authoritative guides for
requirements, training, architecture, testing, FPGA operation, CI and current
[development work](docs/development.md). Historical numerical/timing/physical
records are separated in the [evidence archive](docs/archive/README.md).
`make help` lists workflows; [AGENTS.md](AGENTS.md) contains agent development rules.
