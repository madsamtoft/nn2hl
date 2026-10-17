# Include this file at the end of the repository's main Makefile.
VIVADO_DIR ?= vivado
PARALLELISM ?= 1

.PHONY: fpga-project fpga-synth fpga-build fpga-program fpga-program-only fpga-reports fpga-clean fpga-gui

fpga-project fpga-synth fpga-build: compile-model
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" $(patsubst fpga-%,%,$@) QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

# A recipe after the build prerequisite guarantees order, including with make -j.
fpga-program: fpga-build
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" program QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

# Explicitly reuse the existing bitstream without regenerating or rebuilding it.
fpga-program-only:
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" program QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

fpga-reports fpga-clean:
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" $(patsubst fpga-%,%,$@) QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

fpga-gui:
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" gui QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

# Isolated TX-only diagnostic. This target never builds or programs a model.
FPGA_HEARTBEAT_PART ?= xc7a200tfbv484-2
FPGA_HEARTBEAT_RTL_DIR ?= generated/diagnostics/uart-heartbeat-shengteng-pro
FPGA_HEARTBEAT_BUILD_ROOT ?= vivado/build/uart_heartbeat_shengteng_pro/$(FPGA_HEARTBEAT_PART)/UartHeartbeatTop
FPGA_HEARTBEAT_XDC_DIR ?= $(VIVADO_DIR)/boards/shengteng_pro

.PHONY: fpga-uart-heartbeat
fpga-uart-heartbeat:
	$(SBT) "runMain top.UartHeartbeatTop $(FPGA_HEARTBEAT_RTL_DIR)"
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" build QUANT_MODEL=uart_heartbeat \
		FPGA_TOP=UartHeartbeatTop FPGA_PROJECT=uart_heartbeat FPGA_PART="$(FPGA_HEARTBEAT_PART)" \
		FPGA_RTL_DIR="$(FPGA_HEARTBEAT_RTL_DIR)" FPGA_BUILD_ROOT="$(FPGA_HEARTBEAT_BUILD_ROOT)" \
		FPGA_XDC_DIR="$(FPGA_HEARTBEAT_XDC_DIR)" FPGA_CLOCK_PERIOD_NS=20.0 \
		FPGA_PARAMETER_DIR= FPGA_WRAPPER_DIR= FPGA_MESSAGE_DIR="$(FPGA_HEARTBEAT_BUILD_ROOT)/messages"
