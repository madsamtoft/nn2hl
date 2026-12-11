# From ONNX to an FPGA implementation

Run commands from the repository root in Ubuntu WSL2, with the project's
environment activated:

```bash
cd ~/nn2hl
source .venv/bin/activate
```

This guide covers model preparation through a Vivado implementation and bitstream.
Use [requirements](requirements.md) for dependencies and the
[WSL2 Vivado workflow](WSL2_VIVADO_WORKFLOW.md) for Windows Vivado configuration.
The commands below do not program the board.

## 1. Choose the model, parallelism and memory layout

These three settings describe the configuration. Use the same values at every
hardware stage; each `make` invocation selects its settings independently.

| Setting | Meaning | Default |
| --- | --- | --- |
| `MODEL` | Training/export workflow; also derives the quantized model name | `simple_mnist` |
| `QUANT_MODEL` | Existing extracted model used to generate hardware | `simple_mnist_int8` |
| `PARALLELISM` | Number of hardware lanes, referred to as P | `1` |
| `DUALPORT` | Use true dual-port activation banks | `false` |

Use `PARALLELISM=8`, not `P=8`. Make assignments have no spaces around `=`:
`DUALPORT=true`, not `DUALPORT = true`.

### Models

| Training command setting | Hardware command setting | Workload |
| --- | --- | --- |
| `MODEL=simple_mnist` | `QUANT_MODEL=simple_mnist_int8` | Small convolutional digit classifier |
| `MODEL=mnist` | `QUANT_MODEL=mnist_int8` | Conv/pool classifier, dense layers and Softmax |
| `MODEL=mlp` | `QUANT_MODEL=mlp_int8` | Dense digit classifier |
| `MODEL=denoising_cnn` | `QUANT_MODEL=denoising_cnn_int8` | Image denoising |
| `MODEL=gan` | `QUANT_MODEL=gan_generator_int8` | Generator: 100 noise values to a 28×28 image |

The five workflows in this table use MNIST data. `MODEL=gan` selects its generator
for hardware; there is no `gan_int8` artifact. The registered standalone
`gan_generator` and `gan_discriminator` names are not independent training tasks.
The discriminator has unsupported LeakyReLU/Sigmoid operators. `small_resnet`
can be trained, but its residual branches/Add are unsupported by the hardware.
See [training](training.md) for model structures and export details.

### Parallelism and dual-port combinations

Every model in the table above can be selected with each of the seven
configurations below. That gives **35 selectable configurations** across these
five workflows, not 35 physically validated implementations.

| `PARALLELISM` | `DUALPORT` | Banks per ping-pong buffer | Directory component |
| --- | --- | --- | --- |
| `1` | `false` | Scalar execution | `p1/` |
| `2` | `false` | 2 scalar banks | `p2/` |
| `2` | `true` | 1 true dual-port bank | `p2-dual/` |
| `4` | `false` | 4 scalar banks | `p4/` |
| `4` | `true` | 2 true dual-port banks | `p4-dual/` |
| `8` | `false` | 8 scalar banks | `p8/` |
| `8` | `true` | 4 true dual-port banks | `p8-dual/` |

`PARALLELISM=1 DUALPORT=true` is invalid. Banked parallelism must be a positive
power of two; P=3 or P=6 is invalid. Higher powers of two are experimental:
structural coverage does not establish complete-model simulation, device fit,
routed timing or board support. The table lists the usual P=1/2/4/8 choices.

P=1 is the starting configuration. P=2/4 use banked scalar lanes; Softmax retains
one scalar instance. P=8 has simulation coverage, but existing P=8 routed
evidence fails setup timing at the board's 100 MHz internal clock. Neither
compilation nor successful project creation establishes timing success.

Dual-port memory changes activation storage from P banks to P/2 banks, each with
two ports. It preserves the two-buffer source/destination ownership and does
not duplicate the tensor per lane. BRAM savings depend on tensor size and RAM
packing. It does not change the neural network or require new weights.

The worked commands below use **MNIST, P=8, dual-port memory**, matching the
configuration discussed here. Substitute a model and valid row above to select
another configuration. P=8 remains an experimental implementation attempt.

## 2. Prepare ONNX and extracted artifacts

First check what already exists for the selected model:

```bash
ls artifacts/mnist_int8/model.json
ls artifacts/mnist_int8.onnx artifacts/mnist_exports.json
```

| What exists | What to do |
| --- | --- |
| Extracted `model.json` and all referenced parameter `.hex` files | Continue to RTL generation; no training is needed |
| Exported ONNX and its export manifest, but no extracted model | Run `make extract MODEL=mnist` |
| Neither extracted data nor an existing export | Run `make train-onnx MODEL=mnist` |

For a new model:

```bash
make train-onnx MODEL=mnist
```

This runs QAT, exports ONNX and an export manifest, then extracts `model.json`
and quantized parameters. It does not generate RTL or run Vivado. Training
defaults are five epochs, batch size 64, learning rate `1e-3`, and CPU. For
example, `make train-onnx MODEL=mnist EPOCHS=10 DEVICE=cpu` changes training.

If an export already exists, extraction alone is sufficient:

```bash
make extract MODEL=mnist
```

Do not run both preparation commands unnecessarily. Retraining changes the
weights; changing P or `DUALPORT` does not require retraining or re-extraction.
Preserve trusted artifacts and references before intentional regeneration.

## 3. Optionally compare hardware simulation against saved references

If no trusted reference cohort exists yet, generate one from the extracted data:

```bash
make reference-only MODEL=mnist TEST_VECTORS=10 REFERENCE_SEED=0
```

This can overwrite that reference cohort. Reuse existing matching references
without regenerating them. Then run:

```bash
make test-model MODEL=mnist PARALLELISM=8 DUALPORT=true
make test-nodes MODEL=mnist PARALLELISM=8 DUALPORT=true
```

These use the default Verilator simulator and strict references; they do not
train, synthesize or program hardware. Simulation and routed timing are separate
checks. Avoid `make test` here: that workflow includes training and reference
preparation. See [testing](testing.md) for the scope of each suite.

## 4. Generate the FPGA RTL

```bash
make compile-model QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
```

This reads the extracted model and elaborates Chisel into RTL for
`ShengtengMiniTop`, including the model, memories, UART and clock wrapper.
It writes RTL, initialization resources and identity metadata under
`generated/fpga/mnist_int8/p8-dual/`. Matching RTL is reused; tracked input or
configuration changes invalidate reuse.

It does not run ONNX inference, extraction, training, simulation or Vivado.

## 5. Create, check and open the Vivado project

```bash
make fpga-project QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
make fpga-project-check QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
make fpga-gui QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
```

| Command | Action |
| --- | --- |
| `fpga-project` | Generate/reuse RTL and create/update the project with sources, initialization files, constraints and clock IP |
| `fpga-project-check` | Check an existing project's inputs; also validate completed build results when present |
| `fpga-gui` | Prepare/reuse the project, then open it in Windows Vivado |
| `fpga-gui-only` | Open an existing project without regenerating RTL or creating the project |

None of these commands starts synthesis or implementation. To open an existing
MNIST P=8 dual-port project directly:

```bash
make fpga-gui-only QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
```

Explicit `compile-model` and `fpga-project` steps help inspect intermediate
outputs, but are not mandatory prerequisites you must type: `fpga-build` also
prepares the required RTL and project.

## 6. Synthesize and implement the FPGA design

Before a board build, confirm that the board matches the Mini profile and its
[active pin constraints](../vivado/constraints/artix7_200t_mini.xdc):
`xc7a200tfbv484-2`, 50 MHz input, PLL-generated 100 MHz internal domain, and
the specified reset/UART pins. See [FPGA operation](fpga.md) for board details.

For board synthesis only:

```bash
make fpga-synth QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
make fpga-reports QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
```

For the full synthesis, placement, routing, timing checks and bitstream flow:

```bash
make fpga-build QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
make fpga-project-check QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
make fpga-reports QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true
```

You can go straight to `fpga-build` without first running `fpga-synth`; matching
completed stages are reused. A failure returns nonzero. Check the stage log and
reports rather than treating a created project or an intermediate bitstream as
an accepted build. Review routed setup/hold timing, constraint coverage, clocks,
CDC, methodology and resource utilization. Do not disable timing checks to
treat a failing configuration as a successful implementation.

`make fpga-ooc-synth QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true` is an
alternative **core-only estimate** of `ModelTop`. It has no board pins, PLL,
routed implementation or bitstream; its reports are under `ooc/reports/`.

Building does not program the board. For separately intended SRAM programming
and UART verification, follow [FPGA operation](fpga.md).

## 7. Find the generated project, reports and bitstream

For MNIST, P=8 and `DUALPORT=true`, the default locations are:

| Output | Location |
| --- | --- |
| RTL | `generated/fpga/mnist_int8/p8-dual/` |
| Vivado build root | `vivado/build/mnist_int8/p8-dual/xc7a200tfbv484-2/ShengtengMiniTop/` |
| Project, relative to the build root | `board/project/nn_mnist_int8.xpr` |
| Reports | `board/reports/` |
| Accepted bitstream | `board/nn_mnist_int8.bit` |
| Build receipt | `board/build-receipt.txt` |

The receipt binds accepted results to the model, RTL and build configuration.
With `DUALPORT=false`, the directory is `p8/`; other P values select `p1/`,
`p2/`, `p2-dual/`, `p4/` or `p4-dual/`. Different models use their corresponding
quantized names. Explicit path overrides take precedence over these defaults.
Older dual-port outputs in `p8/` are not moved automatically.

## 8. Avoid repeating your preferred settings

Put local defaults in the Git-ignored `vivado/local.mk`, preserving your existing
Vivado launcher configuration:

```make
MODEL := mnist
QUANT_MODEL := mnist_int8
PARALLELISM := 8
DUALPORT := true
```

Then hardware commands can be written as `make compile-model`,
`make fpga-project`, `make fpga-gui` and `make fpga-build`. Command-line
assignments override these defaults. Keep `MODEL` and `QUANT_MODEL` paired when
switching models; an explicitly configured `QUANT_MODEL` overrides automatic
derivation from `MODEL`.

The training subsystem reads root `config.mk`, not `vivado/local.mk`; continue
to specify `MODEL=mnist` explicitly for `train-onnx` and `extract`.
