# Development Dependencies

This document describes the tools required to build, run, test, and synthesize **nn2hl** on Windows, macOS, and Linux.

## Requirements

| Tool | Purpose | Notes |
| --- | --- | --- |
| GNU Make | Runs project automation in the `Makefile` | Must be available as `make` |
| Python 3 | Training, ONNX processing, and verification | Install project packages with `make ensure-dependencies` |
| JDK 17 | Runs sbt and the Scala/Chisel toolchain | Ensure `java` points to JDK 17 |
| sbt | Compiles and tests the Scala/Chisel project | Uses the sbt version specified in `project/build.properties` |
| Scala | Hardware-generator language | Downloaded and managed by sbt; no separate installation required |
| Verilator 5.x | RTL simulation, linting, and hardware verification | Requires a C++ compiler; use `verilator --version` to verify installation |
| AMD Vivado 2026.1 | FPGA synthesis, implementation, and simulation | Available natively on supported Windows and Linux systems, not macOS |


## Windows

### GNU Make

Install [MSYS2](https://www.msys2.org/) and, in the **MSYS2 UCRT64** terminal, run:

```bash
pacman -S --needed make
```

The project Makefile may use Unix shell commands, so run `make` in a compatible shell (such as MSYS2 or Git Bash) rather than assuming native PowerShell compatibility.

### Python

Install Python 3 from [python.org](https://www.python.org/downloads/windows/). Enable its PATH option when offered. Verify:

```powershell
py -3 --version
```

Make sure `python3` is accessible in the shell used to run the Makefile if its recipes call `python3`.

### Java and sbt

Install [Eclipse Temurin JDK 17](https://adoptium.net/) and [sbt for Windows](https://www.scala-sbt.org/download/) (MSI installer). Verify:

```powershell
java -version
sbt --version
```

No separate Scala installation is required.

### Verilator

Verilator is recommended to run through **Windows Subsystem for Linux (WSL2)**. Native Windows builds are also possible, but require additional setup.

Install WSL2 using PowerShell (Administrator):

```powershell
wsl --install -d Ubuntu
```

Inside the Ubuntu terminal:

```bash
sudo apt update
sudo apt install -y verilator build-essential
```

Verify:

```bash
verilator --version
```

For alternative Windows installation methods, see the [official Verilator installation guide](https://verilator.org/guide/latest/install.html).

**Note:** Verilator installed inside WSL2 is accessible from the WSL environment, not automatically from native Windows terminals.

### Vivado

Install **AMD Vivado 2026.1** using the [AMD installer](https://www.amd.com/en/support/adaptive-socs-and-fpgas/installer-info-general.html). Use the Vivado command prompt or ensure Vivado's `bin` directory is on PATH. Verify:

```powershell
vivado -version
```

## macOS

### GNU Make

Install Apple's Command Line Tools:

```bash
xcode-select --install
```

This provides `make`. To use a newer GNU Make via Homebrew, run `brew install make`; Homebrew generally exposes that version as `gmake` rather than replacing the system `make`.

### Python

Using [Homebrew](https://brew.sh/):

```bash
brew install python
```

### Java and sbt

```bash
brew install openjdk@17 sbt
```

Follow Homebrew's post-install instructions for making Java 17 discoverable and select it as the active JDK. Verify with `java -version`. Scala is managed by sbt.

### Verilator

Install Verilator using Homebrew:

```bash
brew install verilator
```

Verify:

```bash
verilator --version
```

Verilator uses a C++ compiler to build generated simulation executables. Apple's Command Line Tools provide the required compiler.

### Vivado

**Vivado 2026.1 does not run natively on macOS.** Use a supported Windows/Linux machine, a compatible VM, or remote access for synthesis, implementation, and Vivado simulation. The Python and Scala portions of the project can run locally on macOS.

## Linux

### Arch Linux / Omarchy

```bash
sudo pacman -S --needed make python python-pip jdk17-openjdk verilator gcc
```

Install sbt using [SDKMAN!](https://sdkman.io/install/) (or another supported sbt launcher):

```bash
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install sbt
```

To select Java 17 on a system with multiple JDKs, check `archlinux-java status` and choose the Java 17 installation with `sudo archlinux-java set <java-17-environment>`.

### Ubuntu / Debian

```bash
sudo apt update
sudo apt install -y make python3 python3-pip python3-venv openjdk-17-jdk curl zip unzip verilator build-essential
```

Install sbt using [SDKMAN!](https://sdkman.io/install/):

```bash
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install sbt
```

### Vivado on Linux

Install **AMD Vivado 2026.1** from the [AMD installer](https://www.amd.com/en/support/adaptive-socs-and-fpgas/installer-info-general.html), then initialize the environment with the appropriate path:

```bash
source /path/to/Xilinx/2026.1/Vivado/settings64.sh
vivado -version
```

To make this persistent, add the `source` line to your shell's startup file (for example `~/.bashrc` or `~/.zshrc`). Check AMD's supported-Linux distribution list. Other distributions, including Arch/Omarchy, may work but are not officially supported and may need compatibility libraries.

## Project setup (all platforms)

After installing the prerequisites, from the repository root:

```bash
make ensure-dependencies
```

This project target installs or checks Python dependencies as defined by the Makefile. On systems using externally managed Python (for example Arch Linux), use a virtual environment if the target does not create one:

```bash
python3 -m venv .venv
source .venv/bin/activate
make ensure-dependencies
```

On Windows, activate an existing virtual environment using the command appropriate for your shell (for example `.venv\Scripts\Activate.ps1` in PowerShell) before running the target.

## Verify installation

```bash
make --version
python3 --version
java -version
sbt --version
vivado -version
```

Use `py -3 --version` instead of `python3 --version` on Windows if needed. Vivado should be checked on the machine or VM that actually runs it.

## References

- [AMD Vivado 2026.1 supported operating systems](https://docs.amd.com/r/en-US/ug973-vivado-release-notes-install-license/Supported-Operating-Systems)
- [sbt installation](https://www.scala-sbt.org/download/)
- [SDKMAN! installation](https://sdkman.io/install/)
