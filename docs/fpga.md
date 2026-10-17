# FPGA workflow

Run all commands from the repository root. The directory is lowercase `vivado/`. The root Makefile includes `vivado/targets.mk`; `make -f vivado/Makefile ...` operates on existing RTL and does not generate it. Existing extracted model artifacts are required for generation; prepare them with [training](training.md) and check functional correctness with [verification](verification.md).

| Root target | Action | Direct Vivado target |
| --- | --- | --- |
| `fpga-project` | Generate RTL, create an out-of-context project | `project` |
| `fpga-synth` | Generate RTL, synthesize out of context, write reports/checkpoint | `synth` (direct default) |
| `fpga-build` | Generate RTL, synthesize normally, optimize/place/route, write bitstream | `build` |
| `fpga-program` | Complete `fpga-build`, then program | `program` |
| `fpga-program-only` | Program an existing bitstream | `program` |
| `fpga-reports` | List report/log paths | `reports` |
| `fpga-clean` | Delete all Vivado build outputs | `clean` |

Root commands and direct Vivado Make both default to the supported `PARALLELISM=1`. Out-of-context flows default to `FPGA_CLOCK_PORT=FPGA_CLK`, matching the generated `FPGATop` port:

```bash
make fpga-synth MODEL=simple_mnist
make fpga-build MODEL=simple_mnist
make fpga-reports MODEL=simple_mnist
```

To synthesize existing generated RTL without regeneration:

```bash
make -f vivado/Makefile synth QUANT_MODEL=simple_mnist_int8
```

## Configuration and outputs

`vivado/config.mk` defines FPGA defaults and optionally includes ignored `vivado/local.mk` for machine/board settings. Command-line overrides take precedence. `FPGA_PART` defaults to `xc7a200tfbv484-1`; root `PART` is not consumed by this flow. `FPGA_TOP=FPGATop` and `FPGA_PROJECT=nn_<QUANT_MODEL>`. Paths:

- Generated RTL: `generated/fpga/<QUANT_MODEL>/p<PARALLELISM>/`.
- Parameter files: `artifacts/<QUANT_MODEL>/`.
- Optional additional HDL: `vivado/rtl/` (`FPGA_WRAPPER_DIR`).
- Board constraints: `vivado/constraints/` (`FPGA_XDC_DIR`), loaded recursively for board builds.
- Outputs: `vivado/build/<QUANT_MODEL>/p<PARALLELISM>/<FPGA_PART>/<FPGA_TOP>/`, under `ooc/` or `board/`. Each contains a project, logs, checkpoints, and `reports/`; synthesis writes utilization, timing, and timing-check reports. After every flow attempt, Make reads that flow's completed Vivado batch log and writes its `WARNING`, `CRITICAL WARNING`, and `ERROR` diagnostics to `vivado/messages/warnings`, `vivado/messages/critical_warnings`, and `vivado/messages/errors`. These files are overwritten on every run, including a failed flow; each retains the diagnostic identifier and any indented continuation text. The bitstream is `board/<FPGA_PROJECT>.bit`.

Out-of-context synthesis creates a clock constraint from `FPGA_CLOCK_PORT` and `FPGA_CLOCK_PERIOD_NS=10.0`; `FPGA_CORE_XDC` can supply additional constraints. It does not use board pin constraints. Board builds use XDC files from `FPGA_XDC_DIR`. The supplied `artix7_200t_mini.xdc` actively constrains the four FPGATop pins and a 100 MHz clock; the remaining pin map is a commented template. Check its mappings and I/O bank voltages against your board, or select your own constraint directory. The header's claim that all commands are commented is stale.

Clock constraints must match the generated UART timing (100 MHz by default). The generator accepts optional clock-frequency and baud-rate positional arguments; `compile-model` passes only model and parallelism. For another frequency, invoke `sbt "runMain top.FPGATop simple_mnist_int8 1 50000000 115200"` and use matching constraints, then run the direct Vivado Makefile to reuse that RTL. Root FPGA targets regenerate RTL with the default frequency. See [architecture](architecture.md) for the UART interface.

`FPGA_THREADS=6`, `FPGA_PHYS_OPT=1`, and `FPGA_FAIL_TIMING=1` control implementation. Board builds reject negative setup/hold slack by default and keep standard bitstream DRCs enabled. Out-of-context synthesis writes timing reports but does not apply that route-time failure check. Root `make clean` delegates to the Vivado `clean` target, which removes all Vivado build outputs and the latest-run message files; `fpga-clean` runs that same cleanup on its own.

## Platform tools

- Linux/WSL: native `FPGA_VIVADO_LINUX=vivado`. Initialize the installation environment or set the executable path. A Windows installation is not selected automatically in WSL.
- Native Windows: GNU Make in Git Bash/MSYS2, with Bash and standard shell tools. `FPGA_VIVADO_WINDOWS` defaults to `C:/Xilinx/2026.1/Vivado/bin/vivado.bat`; the recipe disables MSYS path conversion.
- macOS: the wrapper runs Docker with `--platform linux/amd64`, mounts the repository, and sources Vivado settings inside the container. It expects the existing image `vivado-runtime:2026.1-rosetta`, install volume `vivado-2026.1`, user volume `vivado-2026.1-user`, and license at `~/.licenses/xilinx/Xilinx.lic`. Override the corresponding `FPGA_DOCKER_*` variables and `FPGA_LICENSE_FILE` as needed. `vivado/docker/Dockerfile.runtime` describes the runtime image; it does not install Vivado into the volume. No VM provisioning or remote execution target is supplied.

Linux/Windows programming uses Vivado hardware manager with `FPGA_HW_SERVER=localhost:3121`, `FPGA_HW_TARGET=*`, and `FPGA_HW_DEVICE=*`; narrow selectors if multiple devices are connected. macOS programming instead uses host `FPGA_OPENFPGALOADER=openFPGALoader`, optional `FPGA_BOARD`, and `FPGA_OPENFPGALOADER_ARGS`; Docker is used only for the build. Direct `program` has no rebuild dependency. Select a board/tool configuration before programming.

Installation details are in [requirements](../notes/REQUIREMENTS.md).

For a separate TX-only heartbeat image and receive-only host capture, see
[UART heartbeat diagnostic](fpga-uart-heartbeat.md). `make fpga-uart-heartbeat`
builds that isolated diagnostic without programming or generating model RTL.
