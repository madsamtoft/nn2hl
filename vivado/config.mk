# Paths are relative to the repository root. Run make there, not in vivado/.
VIVADO_DIR ?= vivado
QUANT_MODEL ?= simple_mnist_int8
PARALLELISM ?= 1

# These board/part defaults come from the supplied GCD example. Change together.
FPGA_PART ?= xc7a200tfbv484-1
FPGA_BOARD ?=
FPGA_TOP ?= FPGATop
FPGA_PROJECT ?= nn_$(QUANT_MODEL)

# Generated Chisel sources stay in their original location.
FPGA_RTL_DIR ?= generated/fpga/$(QUANT_MODEL)/p$(PARALLELISM)/
FPGA_PARAMETER_DIR ?= artifacts/$(QUANT_MODEL)
FPGA_WRAPPER_DIR ?= $(VIVADO_DIR)/rtl
FPGA_XDC_DIR ?= $(VIVADO_DIR)/constraints/
FPGA_BUILD_ROOT ?= $(VIVADO_DIR)/build/$(QUANT_MODEL)/p$(PARALLELISM)/$(FPGA_PART)/$(FPGA_TOP)

# Used only for the core's out-of-context synthesis. Board builds use their XDC.
FPGA_CLOCK_PORT ?= FPGA_CLK
FPGA_CLOCK_PERIOD_NS ?= 10.0
FPGA_CORE_XDC ?=
FPGA_THREADS ?= 6
FPGA_PHYS_OPT ?= 1
FPGA_FAIL_TIMING ?= 1

# Windows: run GNU Make from Git Bash/MSYS2 with native Windows Vivado installed.
FPGA_VIVADO_WINDOWS ?= C:/Xilinx/2026.1/Vivado/bin/vivado.bat
FPGA_VIVADO_LINUX ?= vivado
FPGA_OPENFPGALOADER ?= openFPGALoader
FPGA_OPENFPGALOADER_ARGS ?=
FPGA_HW_SERVER ?= localhost:3121
FPGA_HW_TARGET ?= *
FPGA_HW_DEVICE ?= *

# Reuse the image, volumes and license location from the supplied macOS setup.
FPGA_DOCKER_IMAGE ?= vivado-runtime:2026.1-rosetta
FPGA_DOCKER_INSTALL_VOLUME ?= vivado-2026.1
FPGA_DOCKER_USER_VOLUME ?= vivado-2026.1-user
FPGA_DOCKER_SETTINGS ?= /opt/Xilinx/2026.1/Vivado/settings64.sh
FPGA_DOCKER_MAC_ADDRESS ?= 02:42:ac:11:00:02
FPGA_LICENSE_FILE ?= $(HOME)/.licenses/xilinx/Xilinx.lic

# Machine/board-specific overrides; keep this optional file out of version control.
-include $(VIVADO_DIR)/local.mk
