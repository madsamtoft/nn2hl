# Development Dependencies

This document describes how to install the tools required to train, generate, test, and synthesize **nn2hl** on Windows, macOS, and Linux.

After setup, follow [training](../docs/training.md) to prepare artifacts and [verification](../docs/verification.md) to compare simulated hardware.

## Requirements

| Tool | Purpose | Version / notes |
| --- | --- | --- |
| GNU Make | Runs project workflows | Available as `make` |
| Python 3 | Training, ONNX processing, reference generation | Python 3.12 is used in CI; project packages come from `training/requirements.txt` |
| JDK | Runs sbt and the Scala/Chisel toolchain | **Java 17** |
| sbt | Builds and tests the project | Version selected by `project/build.properties` |
| Scala | Implements the Chisel hardware generator | Managed by sbt; no standalone Scala installation |
| C/C++ compiler | Compiles Verilator and generated simulation code | GCC/G++ or Clang/Clang++; CI builds Verilator using Clang |
| **Verilator** | Native RTL simulation (Make default; optional for helper-based Treadle tests) | CI pins **5.044 (tag `v5.044`)** |
| AMD Vivado | FPGA synthesis, implementation, and programming | Wrapper configuration uses **2026.1**; native Windows/Linux or the macOS Docker wrapper |

**Why Verilator is pinned:** `ModelTopTest` has been verified to pass with Verilator **5.044** on Omarchy. Verilator **5.052** fails compiling ChiselTest's generated `ModelTop-harness.cpp` (`WData` is not declared). Do **not** rely on whichever Verilator version a package manager currently provides. Build tag `v5.044` from source, as in the GitHub Actions workflow.

Verilator 5.044 alone does not avoid the split-build PCH incompatibility with ChiselTest 0.6.2. The shared simulator helper applies the aggregate-build compatibility flags documented in [testing](../docs/testing.md#verilator-split-build-compatibility).

The specified tools do not alone pin every dependency: use the repository's sbt configuration and Python requirements for the rest of the project. Version 5.044 has been verified locally for `ModelTopTest`; this does not guarantee that every test and operating system combination has been validated.

## Windows (recommended: WSL2 Ubuntu)

Install **WSL2** from PowerShell as Administrator:

```powershell
wsl --install -d Ubuntu
```

If WSL2 was just installed, restart if prompted. Open the **Ubuntu** terminal and perform the Linux installation steps below (under **Ubuntu / Debian**) for Make, Python, Java, sbt, and Verilator. Run the project's Makefile and test commands from that Ubuntu terminal.

For best performance, clone the repository into the WSL filesystem (e.g. `~/Projects/nn2hl`) rather than into `/mnt/c`.

### Vivado on Windows

Install **AMD Vivado 2026.1** natively using the [AMD installer](https://www.amd.com/en/support/adaptive-socs-and-fpgas/installer-info-general.html). Open its supported command prompt or add Vivado's `bin` directory to PATH, then run:

```powershell
vivado -version
```

Vivado installed in Windows is not automatically available as a Linux `vivado` executable inside WSL2. Run Vivado-based flows in the native Windows environment or arrange a separately supported Linux/remote setup. The checked-in FPGA Makefile expects GNU Make and Bash from Git Bash/MSYS2 and invokes `FPGA_VIVADO_WINDOWS` directly; see [FPGA workflow](../docs/fpga.md).

For an alternative native Windows Verilator installation, consult the [Verilator documentation](https://verilator.org/guide/latest/install-cmake.html); this project documents and recommends WSL2 for reproducibility.

## macOS

### GNU Make and build tools

Install Apple's Command Line Tools:

```bash
xcode-select --install
```

These supply `make`, Git and a C/C++ compiler. If you install a newer GNU Make with Homebrew (`brew install make`), Homebrew typically provides it as `gmake` unless you update PATH.

### Python, Java, sbt, and Verilator build prerequisites

Install [Homebrew](https://brew.sh/) if it is not already installed, then:

```bash
brew install python@3.12 openjdk@17 sbt autoconf flex bison help2man
```

Use Homebrew's post-install instructions to make Java 17 the active JDK. For example, set `JAVA_HOME` using the Homebrew JDK path appropriate to your computer and verify:

```bash
java -version
sbt --version
python3.12 --version
```

Use `python3.12` explicitly if `python3` points to another version. The project Makefile's `PYTHON` setting may need to be overridden accordingly.

### Build Verilator 5.044 from source

```bash
mkdir -p "$HOME/Tools"
cd "$HOME/Tools"
git clone --depth 1 --branch v5.044 https://github.com/verilator/verilator.git verilator-5.044-src
cd verilator-5.044-src

unset VERILATOR_ROOT
autoconf
./configure --prefix="$HOME/.local/verilator-5.044"
make -j"$(sysctl -n hw.ncpu)"
make install
```

Add this Verilator installation to PATH for the current terminal:

```bash
export PATH="$HOME/.local/verilator-5.044/bin:$PATH"
```

For persistence, add the same export line to your shell startup file (normally `~/.zshrc`). Verify:

```bash
command -v verilator
verilator --version
```

The output **must** identify version `5.044`.

### Vivado

Vivado does not run natively on macOS. The checked-in Make workflow selects `vivado/docker/vivado-docker` on macOS, using an existing Linux amd64 Docker image, installation volumes, and license. Docker needs a compatible Linux VM/runtime; these resources are not provisioned by Make. A separate Linux/Windows or remote installation is also possible. See [FPGA workflow](../docs/fpga.md) for the exact configuration. Python/Scala/Verilator workflows can run locally.

## Linux

### Arch Linux / Omarchy

Install the project's general prerequisites and Verilator build tools:

```bash
sudo pacman -S --needed \
  git base-devel make python python-pip jdk17-openjdk \
  autoconf flex bison perl help2man clang curl zip unzip
```

**Do not install `verilator` from pacman for this project.** Arch's packaged version can differ from the required `5.044`. The system-provided version may remain installed, but the pinned installation must appear first in PATH.

Install sbt via [SDKMAN!](https://sdkman.io/install/) or another supported sbt launcher:

```bash
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install sbt
```

If multiple Java versions are installed, inspect `archlinux-java status` and select Java 17 using `sudo archlinux-java set <java-17-environment>`.

Then follow **Build Verilator 5.044 on Linux** below.

### Ubuntu / Debian (also used inside Windows WSL2)

```bash
sudo apt update
sudo apt install -y \
  git make python3 python3-pip python3-venv openjdk-17-jdk \
  curl zip unzip build-essential clang autoconf flex bison \
  perl help2man libfl-dev
```

Install sbt:

```bash
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install sbt
```

If the distribution's default Python is not 3.12, install or select Python 3.12 separately when matching CI is important. Prefer Python virtual environments to global pip installation.

Then follow **Build Verilator 5.044 on Linux** below.

### Build Verilator 5.044 on Linux

This mirrors the pinned GitHub Actions source build and keeps Verilator separate from operating-system packages:

```bash
mkdir -p "$HOME/Tools"
cd "$HOME/Tools"
git clone --depth 1 --branch v5.044 https://github.com/verilator/verilator.git verilator-5.044-src
cd verilator-5.044-src

unset VERILATOR_ROOT
autoconf
./configure --prefix="$HOME/.local/verilator-5.044"
make -j"$(nproc)"
make install
```

Activate the pinned installation for the current terminal:

```bash
export PATH="$HOME/.local/verilator-5.044/bin:$PATH"
hash -r
```

To activate it automatically in future terminals, append that PATH export to `~/.bashrc` (Bash) or `~/.zshrc` (Zsh). If an old `VERILATOR_ROOT` is configured in your shell, remove it so the pinned executable uses the matching installed headers.

Verify:

```bash
command -v verilator
verilator --version
verilator -V
```

The executable should come from `~/.local/verilator-5.044/bin/verilator`, and the version must be **5.044**. If compilation output still includes `/usr/share/verilator/include`, investigate PATH / `VERILATOR_ROOT`: the simulator might still be using the system installation.

### Vivado on Linux

Install **AMD Vivado 2026.1** from the [AMD installer](https://www.amd.com/en/support/adaptive-socs-and-fpgas/installer-info-general.html) and initialize it using the installed location:

```bash
source /path/to/Xilinx/2026.1/Vivado/settings64.sh
vivado -version
```

Add the `source` line to your shell's startup file if desired. AMD documents supported Linux distributions; Arch/Omarchy is not officially supported and may require compatibility libraries (for example an older ncurses ABI).

## Project setup (all platforms)

From the repository root, create and activate a virtual environment before running Python dependency installation.

**Linux / macOS / Windows WSL2:**

```bash
cd /path/to/nn2hl
python3 -m venv .venv
source .venv/bin/activate
make ensure-dependencies
```

On macOS, replace `python3 -m venv` with `python3.12 -m venv` if needed to use Python 3.12. If `config.mk` points `PYTHON` to a non-virtual-environment interpreter, override it (for example `make ensure-dependencies PYTHON=.venv/bin/python`). Ensure the Python selected by the Makefile is the virtual environment's Python.

**Native Windows (only if using supported native Makefile commands):** activate `.venv` using the shell's corresponding command, e.g. `.venv\Scripts\Activate.ps1` in PowerShell.

Scala dependencies are downloaded by sbt when the build runs; a separate Scala installation is not required.

## Verify installation

Run these from the shell in which you will build and test:

```bash
make --version
python3 --version
java -version
sbt --version
verilator --version
command -v verilator
```

Verilator **must be 5.044**. The Java runtime must be **17**. In CI, Python **3.12** is used. Check Vivado separately on the Windows/Linux system, VM, or remote machine that actually runs it:

```bash
vivado -version
```

As a model check after creating extracted artifacts with `make train-onnx MODEL=simple_mnist` (this trains the model):

```bash
make reference-only MODEL=simple_mnist
make test-model MODEL=simple_mnist PARALLELISM=1
```

A previous local ModelTop test run was observed to pass on Omarchy using Verilator 5.044; this is a historical compatibility observation, not a validation of the current checkout. Other tests may require additional model artifacts or reference generation before they can run.

## References

- [Verilator installation from Git](https://verilator.org/guide/latest/install.html)
- [Verilator repository, tag v5.044](https://github.com/verilator/verilator/tree/v5.044)
- [Verilator Windows CMake installation](https://verilator.org/guide/latest/install-cmake.html)
- [AMD Vivado 2026.1 supported operating systems](https://docs.amd.com/r/en-US/ug973-vivado-release-notes-install-license/Supported-Operating-Systems)
- [sbt installation](https://www.scala-sbt.org/download/)
- [SDKMAN! installation](https://sdkman.io/install/)