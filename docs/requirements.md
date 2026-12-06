# Requirements and setup

Run project commands from the repository root. This is the single setup guide;
[training](training.md), [testing](testing.md) and [FPGA operation](fpga.md) describe
workflows rather than repeating installation steps.

## Repository tool versions

| Tool | Repository configuration / purpose |
| --- | --- |
| GNU Make, Bash, Git | Public workflows and Vivado wrappers |
| Python | CI selects 3.12; local historical validation also used 3.13 |
| JDK | Java 17 in CI |
| sbt | 1.12.15 in `project/build.properties`; Scala dependencies downloaded on first build |
| Scala / Chisel / ChiselTest | 2.13.14 / 3.6.1 / 0.6.2 in `build.sbt` |
| Verilator | CI pins tag `v5.044`; C++ compiler and build tools required |
| Vivado | FPGA defaults select 2026.1, Artix-7 `xc7a200tfbv484-2` |
| FPGA access | Digilent JTAG, CH340 USB-UART; openFPGALoader on macOS, Vivado hardware manager on Linux/Windows |
| Docker on macOS | Existing Linux amd64 Vivado runtime, installation/user volumes and license; not provisioned by Make |

The tested simulator pairing is ChiselTest 0.6.2 with Verilator 5.044. Other
versions are not established substitutes: 5.052 previously failed compiling a
model harness. The retained [simulator compatibility settings](testing.md#simulator-and-host-resources)
address separate PCH and context-thread issues. A compiler with C++20 support is
needed for the generated native simulation code.

## Host tools

On Linux/WSL, install GNU Make, Bash, Python with venv/pip, Java 17, an sbt
launcher, a C/C++ compiler and Verilator's source-build prerequisites (autoconf,
flex, bison, Perl and help2man). CI's exact build is in the
[hardware setup action](../.github/actions/setup-hardware/action.yml).
On macOS, Xcode Command Line Tools provide Make/compiler tools; install the
remaining prerequisites with your normal package manager. Ensure the intended
Java, Python and Verilator appear first in PATH.

To reproduce the pinned Verilator source build on Linux/macOS, use a separate
tools directory outside this checkout:

```bash
git clone --depth 1 --branch v5.044 https://github.com/verilator/verilator.git verilator-5.044-src
cd verilator-5.044-src
unset VERILATOR_ROOT
autoconf
./configure --prefix="$HOME/.local/verilator-5.044"
make -j2
make install
export PATH="$HOME/.local/verilator-5.044/bin:$PATH"
```

Add the PATH setting to your shell configuration as appropriate. A stale
`VERILATOR_ROOT` can select headers from another installation.
Windows developers can use WSL2 for Python/Scala/Verilator. Native Windows FPGA
Make recipes require GNU Make and Bash (Git Bash/MSYS2) with native Vivado;
a Windows Vivado installation is not automatically a Linux executable in WSL.

## Python environment

From the repository root:

```bash
python3 -m venv .venv
source .venv/bin/activate
make ensure-dependencies
```

Developer dependencies are pinned in [training/requirements.txt](../training/requirements.txt).
The California Housing provider uses scikit-learn to load and standardize features.
Make selects `.venv/bin/python` on Linux, `.venv/Scripts/python.exe`
on Windows and `python3` on macOS. Activate the environment or pass `PYTHON`
explicitly, for example `PYTHON=.venv/bin/python`. Native Windows activation
syntax depends on the shell.

For the reproducible numerical/test environment, use
[ci/requirements.txt](../ci/requirements.txt) and the CPU PyTorch versions in
[ci/training-requirements.txt](../ci/training-requirements.txt), following the
[Python setup action](../.github/actions/setup-python/action.yml):

```bash
python -m pip install -r ci/requirements.txt
python -m pip install --index-url https://download.pytorch.org/whl/cpu -r ci/training-requirements.txt
python -m pip install pyserial
python -m pip check
```

The last installation supplies UART imports required by the full Python suite.
**Known CI gap:** the current setup action omits pyserial because neither CI
requirements file lists it. Developer requirements include it but omit PyYAML,
which CI tests need. The sequences above describe the distinction; dependency
files and CI behavior were not changed by the documentation cleanup.

## FPGA tools and installation checks

Install Vivado separately and verify its version on the machine/container that
actually runs it. macOS uses the existing repository Docker wrapper; see
[FPGA platform tools](fpga.md#platform-tools) for configuration variables and
license/volume expectations. Do not expect the Make targets to install Vivado,
create the runtime image, provision a VM or obtain a license.

```bash
make --version
python --version
java -version
sbt --version
verilator --version
python -m pip check
```

Check `vivado -version` in the vendor environment and `openFPGALoader --version`
on a macOS programming host. These checks establish availability, not successful
training, simulation or physical verification. Start with the
[README workflow](../README.md) after setup.
