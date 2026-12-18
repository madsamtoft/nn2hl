# Paths are relative to the repository root. Run make there, not in vivado/.
VIVADO_DIR ?= vivado
MODEL ?= simple_mnist
QUANT_MODEL ?= $(if $(filter %_int8,$(MODEL)),$(MODEL),$(if $(filter gan,$(MODEL)),gan_generator_int8,$(MODEL)_int8))
PARALLELISM ?= 1
DUALPORT ?= false
PIPELINING ?= 0
ifneq ($(PIPELINING),0)
ifneq ($(PIPELINING),1)
$(error PIPELINING must be 0 or 1)
endif
endif
PYTHON ?= python3

# Load overrides before deriving the selected profile's paths and clocking.
-include $(VIVADO_DIR)/local.mk

ifneq ($(DUALPORT),true)
ifneq ($(DUALPORT),false)
$(error DUALPORT must be true or false)
endif
endif

# The generated wrapper requires the Mini clock/reset/UART interface. A different
# part is permitted only with an explicitly selected matching board XDC.
FPGA_PROFILE ?= shengteng_mini
FPGA_PART ?= xc7a200tfbv484-2
FPGA_TOP ?= ShengtengMiniTop
ifneq ($(FPGA_PROFILE):$(FPGA_TOP),shengteng_mini:ShengtengMiniTop)
$(error Only shengteng_mini:ShengtengMiniTop is supported by this RTL)
endif
FPGA_PROJECT ?= nn_$(QUANT_MODEL)
FPGA_VERSION := 2026.1

# Tcl owns the vendor clock implementation. The output also sets the UART divisor.
FPGA_CLOCKING ?= 1
CLOCK_INPUT_MHZ ?= 50
CLOCK_OUTPUT_MHZ ?= 100
CLOCK_PRIMITIVE ?= PLL
FPGA_BAUD_RATE ?= 1000000
FPGA_INPUT_MODE ?= quantized
FPGA_INPUT_CONTRACT ?=

ifneq ($(FPGA_CLOCKING):$(CLOCK_INPUT_MHZ):$(CLOCK_OUTPUT_MHZ):$(CLOCK_PRIMITIVE),1:50:100:PLL)
$(error Mini requires FPGA_CLOCKING=1 CLOCK_INPUT_MHZ=50 CLOCK_OUTPUT_MHZ=100 CLOCK_PRIMITIVE=PLL)
endif

# Keep scalar and dual-port RTL/projects separate; explicit paths still win.
FPGA_RTL_DIR ?= generated/fpga/$(QUANT_MODEL)/p$(PARALLELISM)$(if $(filter true,$(DUALPORT)),-dual)$(if $(filter 1,$(PIPELINING)),-pipeline)/
FPGA_PARAMETER_DIR ?= artifacts/$(QUANT_MODEL)
FPGA_WRAPPER_DIR ?= $(VIVADO_DIR)/rtl
FPGA_XDC_DIR ?= $(VIVADO_DIR)/constraints/
ifneq ($(FPGA_PART),xc7a200tfbv484-2)
ifeq ($(patsubst %/,%,$(FPGA_XDC_DIR)),$(VIVADO_DIR)/constraints)
$(error FPGA_PART=$(FPGA_PART) requires an explicit FPGA_XDC_DIR for the actual board)
endif
endif
FPGA_BUILD_ROOT ?= $(VIVADO_DIR)/build/$(QUANT_MODEL)/p$(PARALLELISM)$(if $(filter true,$(DUALPORT)),-dual)$(if $(filter 1,$(PIPELINING)),-pipeline)/$(FPGA_PART)/$(FPGA_TOP)
FPGA_PROJECT_FILE = $(FPGA_BUILD_ROOT)/board/project/$(FPGA_PROJECT).xpr
FPGA_MESSAGE_DIR ?= $(FPGA_BUILD_ROOT)/messages
FPGA_RUNTIME ?= $(if $(filter Darwin,$(shell uname -s)),docker,$(if $(findstring microsoft,$(shell uname -r | tr A-Z a-z)),wsl,native))
REQUANTIZE_FRACTIONAL_BITS ?= 32
SOFTMAX_FRACTIONAL_BITS ?= 24

# Used only for the core's out-of-context synthesis. Board builds use their XDC.
FPGA_CLOCK_PORT ?= FPGA_CLK
FPGA_CLOCK_PERIOD_NS ?= 10.0
FPGA_CORE_XDC ?=
FPGA_THREADS ?= 2
# Per-run limits inherit the existing setting. Lower synthesis independently in
# small VMs without changing the implementation's established thread count.
FPGA_SYNTH_THREADS ?= $(FPGA_THREADS)
FPGA_IMPL_THREADS ?= $(FPGA_THREADS)
FPGA_PHYS_OPT ?= 1
FPGA_POST_ROUTE_PHYS_OPT ?= 0
FPGA_FAIL_TIMING ?= 1
FPGA_ASYNC_IO_TCL ?= $(VIVADO_DIR)/clocking/async_io.tcl

# Windows: run GNU Make from Git Bash/MSYS2 with native Windows Vivado installed.
FPGA_VIVADO_WINDOWS ?= C:/Xilinx/2026.1/Vivado/bin/vivado.bat
FPGA_VIVADO_WSL ?= /mnt/d/Programmer/Vivado/2026.1/Vivado/bin/vivado.bat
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
