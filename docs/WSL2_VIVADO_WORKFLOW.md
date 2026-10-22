# WSL2 Ubuntu and Windows Vivado 2026.1

Run these commands in **Ubuntu WSL2** from the repository root. Make calls the
Windows Vivado batch launcher through `vivado/scripts/vivado-wsl.sh`; no manual
PowerShell, CMD, or Git Bash session is needed. The launcher maps this WSL
checkout to a temporary Windows drive letter. Vivado reads the generated RTL,
parameter initialization files, constraints, project, and reports from the same
checkout; there is no copy or sync step.

For a step-by-step model-to-bitstream walkthrough and the model/P/dual-port
combination table, see [ONNX to FPGA](ONNX_TO_FPGA.md).

## Start a new terminal session

1. Open Ubuntu WSL2 in Windows Terminal and enter the checkout:

   ```bash
   cd ~/nn2hl
   git status --short --branch
   git pull --ff-only
   source .venv/bin/activate
   ```

   Preserve local changes before pulling; `git pull --ff-only` will stop if it
   cannot update cleanly. If `.venv` does not exist, follow
   [requirements](requirements.md) to create it and install dependencies. The
   project uses Java 17, sbt, Python dependencies, and Verilator for model tests.
   Check the installed tools with `make help`, `java -version`, `sbt --version`,
   `verilator --version`, `command -v cmd.exe`, and `command -v wslpath`.

2. Put the Windows Vivado location in the Git-ignored `vivado/local.mk`:

   ```make
   FPGA_VIVADO_WSL := /mnt/d/Programmer/Vivado/2026.1/Vivado/bin/vivado.bat
   ```

   This accepts a WSL path or a Windows drive path such as
   `D:\Programmer\Vivado\2026.1\Vivado\bin\vivado.bat`. The default matches the
   installation above. Check access without starting a build:

   ```bash
   test -f /mnt/d/Programmer/Vivado/2026.1/Vivado/bin/vivado.bat
   bash vivado/scripts/vivado-wsl.sh \
     /mnt/d/Programmer/Vivado/2026.1/Vivado/bin/vivado.bat -version
   ```

   The launcher preserves Vivado's actual exit code. It reports missing Windows
   interop or a missing batch file. Do not change line endings on AMD's `.bat`.

## Confirm the board before implementation

The generated physical top is `ShengtengMiniTop`: a **50 MHz** input, PLL
generated **100 MHz** internal clock, active-low reset, and RX/TX UART pins.
The repository's supplied board profile assumes an EmbedFire Shengteng Mini
with `xc7a200tfbv484-2`, clock W19, reset Y19, RX W17 and TX V17. Check the
device marking or board documentation, clock, pin map, bank voltages and cable
against [the active XDC](../vivado/constraints/artix7_200t_mini.xdc) before
running `fpga-build` or `fpga-program`. An out-of-context or board synthesis
result cannot establish those physical facts.

`FPGA_PART` and `FPGA_XDC_DIR` can be set in `vivado/local.mk` for a different
part with the **same** physical clock/reset/UART interface. A nondefault part
requires an explicit constraint directory inside this checkout; for example:

```make
FPGA_PART := <verified-device-part>
FPGA_XDC_DIR := vivado/my-verified-board-constraints
```

Place only the constraints for that board in the selected directory. Project
creation fails when it contains no `.xdc`. The Mini clock wrapper, UART and
reset design remain fixed. A board with a different clock, reset, or pin
interface needs a reviewed hardware/constraint change before a bitstream build.
The combined `fpga-verify` runner remains specifically tied to the Mini profile.

## Select and prepare a model

All model commands run from the repository root. `MODEL` selects the training
workflow; `QUANT_MODEL` selects an extracted artifact directory. The configured
hardware workflow list in [config.mk](../config.mk) is:

| `MODEL` | `QUANT_MODEL` | Workload |
| --- | --- | --- |
| `simple_mnist` | `simple_mnist_int8` | Small convolutional digit classifier |
| `mnist` | `mnist_int8` | Conv/pool classifier with dense layers and Softmax |
| `mlp` | `mlp_int8` | Dense digit classifier |
| `denoising_cnn` | `denoising_cnn_int8` | Image-to-image denoiser |
| `gan` | `gan_generator_int8` | Dense generator: 100 noise values to a 28×28 image |

`MODEL=gan` automatically selects `gan_generator_int8`; there is no `gan_int8`
artifact. The registry also contains `gan_generator` and `gan_discriminator`,
which are not independent training tasks. The discriminator contains unsupported
LeakyReLU/Sigmoid operators and is not a supported hardware workload.
`small_resnet` is available for training but excluded from the hardware workflow
because residual branches/Add are unsupported. See [training](training.md) for
model structures and [architecture](architecture.md) for execution limits.
Being listed does not establish device capacity, routed timing or board validation.

For a missing model, prepare only that model:

```bash
make train-onnx MODEL=mnist
```

Substitute any of the five workflow names above. If you already have exported
ONNX and its export manifest, use `make extract MODEL=mnist` instead. Training
and extraction write artifacts; preserve trusted artifacts and references before
intentional regeneration. RTL generation itself does not train or need reference
vectors. For saved-model simulation, prepare references only when absent:

```bash
make reference-only MODEL=mnist TEST_VECTORS=10 REFERENCE_SEED=0
make test-model MODEL=mnist PARALLELISM=1
```

`reference-only` can overwrite the selected reference cohort; reuse an existing
strict cohort without running that command again.

## Generate and inspect a configuration

`QUANT_MODEL` selects the extracted model data and `PARALLELISM` selects the
actual hardware lanes, including the positional Chisel argument. The RTL and
Vivado output paths contain `p<P>`; the selected model's referenced
parameter `.hex` files are generated during Chisel elaboration and registered
with the Vivado project. Prepare missing data using the model workflow above.
Use the same model and P for every stage; `MODEL=mnist` is equivalent to
`QUANT_MODEL=mnist_int8` for these build commands.

```bash
make compile-model QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-project QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-project-check QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-gui QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

`fpga-project` creates or reuses the persistent Vivado project without running
synthesis. `fpga-gui` opens that same project. To leave the terminal free, start
Make in the background and keep its log:

```bash
mkdir -p build
nohup make fpga-gui QUANT_MODEL=simple_mnist_int8 PARALLELISM=1 \
  >build/vivado-gui-p1.log 2>&1 </dev/null &
```

If the project was already built and only the GUI is needed, use
`make fpga-gui-only QUANT_MODEL=simple_mnist_int8 PARALLELISM=1`. On WSL2,
Windows Vivado provides the GUI. The headless macOS Docker runtime does not.

To create separate projects for all five existing model artifacts at P=1:

```bash
for model in simple_mnist mnist mlp denoising_cnn gan; do
  make fpga-project MODEL="$model" PARALLELISM=1 || break
done
```

This creates projects without synthesis or programming. `PARALLELISM=2` and
`PARALLELISM=4` select banked scalar lanes with scalar Softmax fallback. Default
P=1 remains the starting point; each model/P needs its own validation.

For P=8, substitute `PARALLELISM=8` in **every** command. Its RTL lives at
`generated/fpga/simple_mnist_int8/p8/`, with a separate Vivado build under
`vivado/build/simple_mnist_int8/p8/`. P=8 has simulation coverage but is not a
validated 100 MHz physical configuration; existing P=8 routing evidence fails
setup timing. Begin board work with P=1 or a separately validated P=4 build.

## Synthesize, inspect reports and build the board image

```bash
make fpga-synth QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-reports QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

`fpga-synth` runs synthesis of the **board project** and writes reports. It is
separate from project creation. For a separate core-only estimate, run:

```bash
make fpga-ooc-synth QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

That target synthesizes `ModelTop` out of context with a 10 ns core clock by
default and writes `ooc/reports/synth_utilization.rpt` and
`ooc/reports/synth_timing.rpt` in the same model/P/part build tree. It has no
board pins, PLL or routed timing and produces no bitstream. It is separate from
the board synthesis reports. Inspect
`vivado/build/simple_mnist_int8/p1/<part>/ShengtengMiniTop/board/reports/`:
`synth_utilization.rpt` lists LUT, DSP and BRAM use;
`synth_timing.rpt` and `synth_check_timing.rpt` show timing and constraint
coverage. Synthesis timing is an estimate. The GUI can open the same project.

After confirming the part and constraints, placement, routing, timing checks
and bitstream generation use:

```bash
make fpga-build QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-project-check QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
make fpga-reports QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

Read `route_utilization.rpt`, `route_timing.rpt`, `route_check_timing.rpt`,
clock/exception/CDC reports and the Vivado log. The accepted bitstream is
`board/nn_simple_mnist_int8.bit` in that configuration's build tree. A success
receipt binds it to model, RTL, part, constraints and tool settings. If timing,
constraints or a Vivado stage fail, Make returns nonzero. The build can take a
long time; start it intentionally.

## Optional dual-port activation memory

If needed, enable true dual-port activation memory with `DUALPORT=true`:

```bash
make compile-model QUANT_MODEL=simple_mnist_int8 PARALLELISM=2 DUALPORT=true
make fpga-project QUANT_MODEL=simple_mnist_int8 PARALLELISM=2 DUALPORT=true
```

The default is `DUALPORT=false`: P scalar banks per
ping-pong buffer. Setting it to `true` uses P/2 true dual-port banks per buffer
while preserving the two-buffer ownership. This option requires power-of-two
P>=2 (for example, `PARALLELISM=2`, `4` or `8`); it does not apply to P=1.

Use `DUALPORT=true` consistently for subsequent Make commands. Make forwards
it as `-Dnn2hl.dualPortActivation=true` and tracks it in the RTL cache.
Dual-port outputs automatically use a `-dual` suffix on the parallelism directory.
For `QUANT_MODEL=mnist_int8 PARALLELISM=8 DUALPORT=true`, the locations are:

- RTL: `generated/fpga/mnist_int8/p8-dual/`
- Project: `vivado/build/mnist_int8/p8-dual/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_mnist_int8.xpr`

Scalar outputs retain `p8/`. Explicit `FPGA_RTL_DIR` and `FPGA_BUILD_ROOT`
overrides still take precedence. Older dual-port outputs in `p8/` are not moved;
rerun `fpga-project` with `DUALPORT=true` to generate the separate project.
BRAM savings depend on tensor size and RAM packing; this option does not
establish routed timing or physical-board support.

## Program and test the physical board

Connect the compatible Windows JTAG cable and start the AMD hardware server if
your setup needs one. Windows Vivado handles the device connection; the WSL
terminal still runs Make. Programming changes FPGA **SRAM** and requires a
bitstream built for the verified board:

```bash
make fpga-program-only QUANT_MODEL=simple_mnist_int8 PARALLELISM=1
```

`fpga-program` first builds and then programs; use it only when that full
sequence is intended. Select a specific cable/device through
`FPGA_HW_TARGET` and `FPGA_HW_DEVICE` in `vivado/local.mk` if discovery finds
more than one. No flash programming is performed.

For the Mini UART path, `make verify-uart MODEL=simple_mnist PARALLELISM=1`
checks an **already programmed** image against existing strict reference
vectors, without programming. `make fpga-verify MODEL=simple_mnist
PARALLELISM=1` is the full Mini build/program/verify sequence. See the
[FPGA operation guide](fpga.md) for reference preparation, serial-port
selection and the limits of historical physical evidence.

## Troubleshooting

- `Windows interop is unavailable`: check `command -v cmd.exe`,
  `command -v wslpath`, WSL interop settings and that this is WSL2. The launcher
  starts CMD from `/mnt/c`, then maps the checkout with `pushd` to avoid CMD's
  UNC working-directory fallback.
- `Windows Vivado batch launcher was not found`: update `FPGA_VIVADO_WSL` in
  `vivado/local.mk`. Use `test -f` on the WSL path. Keep Windows `.bat` files in
  their original CRLF format.
- `/usr/bin/env: 'bash\r'`: pull the LF-normalized shell scripts. The repository
  has `.gitattributes` rules for `.sh`, `.bat` and `.cmd` line endings.
- `Missing value for configuration variable`: the Tcl parser accepts both
  `KEY=VALUE` and the Windows batch launcher's `KEY VALUE`. Empty `CORE_XDC`
  is omitted from Make's argument list.
- `Parameter initialization file missing`: rerun `make compile-model` for the
  same model and P. Project creation and the identity check inspect each
  `.INIT_FILE` reference; they do not rely on manually copied or stale files.
- `Project inputs changed` or receipt mismatch: run `make fpga-project` for the
  selected model/P/part, then rerun the intended stage. Do not reuse a bitstream
  from a different configuration.
- A P=8 timing failure is a physical result, even if RTL simulation passes.
  Inspect routed timing before considering board programming.

For debugging only, `make -n fpga-project QUANT_MODEL=simple_mnist_int8
PARALLELISM=8` shows the generated Make commands, including Chisel's
positional P. Normal operation does not require typing `sbt runMain` directly.
