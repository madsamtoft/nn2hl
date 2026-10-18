# Paths are relative to the repository root. Run make there, not in vivado/.
VIVADO_DIR ?= vivado
QUANT_MODEL ?= simple_mnist_int8
PARALLELISM ?= 1

# Load overrides before deriving the selected profile's paths and clocking.
-include $(VIVADO_DIR)/local.mk

# The Mini is the sole physical board target. Reject stale local overrides.
FPGA_PROFILE ?= shengteng_mini
FPGA_PART ?= xc7a200tfbv484-2
FPGA_TOP ?= ShengtengMiniTop
ifneq ($(FPGA_PROFILE):$(FPGA_TOP):$(FPGA_PART),shengteng_mini:ShengtengMiniTop:xc7a200tfbv484-2)
$(error Only shengteng_mini:ShengtengMiniTop:xc7a200tfbv484-2 is supported)
endif
FPGA_PROJECT ?= nn_$(QUANT_MODEL)

# Tcl owns the vendor clock implementation. The output also sets the UART divisor.
FPGA_CLOCKING ?= 1
CLOCK_INPUT_MHZ ?= 50
CLOCK_OUTPUT_MHZ ?= 100
CLOCK_PRIMITIVE ?= PLL
FPGA_BAUD_RATE ?= 115200

ifneq ($(FPGA_CLOCKING):$(CLOCK_INPUT_MHZ):$(CLOCK_OUTPUT_MHZ):$(CLOCK_PRIMITIVE),1:50:100:PLL)
$(error Mini requires FPGA_CLOCKING=1 CLOCK_INPUT_MHZ=50 CLOCK_OUTPUT_MHZ=100 CLOCK_PRIMITIVE=PLL)
endif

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
FPGA_ASYNC_IO_TCL ?= $(VIVADO_DIR)/clocking/async_io.tcl

# Windows: run GNU Make from Git Bash/MSYS2 with native Windows Vivado installed.
FPGA_VIVADO_WINDOWS ?= C:/Xilinx/2026.1/Vivado/bin/vivado.bat
FPGA_VIVADO_LINUX ?= vivado
FPGA_OPENFPGALOADER ?= openFPGALoader
FPGA_OPENFPGALOADER_ARGS ?= -c digilent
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
