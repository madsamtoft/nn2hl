# Called from the repository root: make -f vivado/Makefile synth ...
.DEFAULT_GOAL := synth
SHELL := bash
.SHELLFLAGS := -eu -o pipefail -c

VIVADO_DIR ?= vivado
include $(VIVADO_DIR)/config.mk
FPGA_MESSAGE_DIR ?= $(VIVADO_DIR)/messages

ifeq ($(OS),Windows_NT)
VIVADO_COMMAND = MSYS2_ARG_CONV_EXCL='*' MSYS_NO_PATHCONV=1 "$(FPGA_VIVADO_WINDOWS)"
else ifeq ($(shell uname -s),Darwin)
VIVADO_COMMAND = bash "$(VIVADO_DIR)/docker/vivado-docker"
else
VIVADO_COMMAND = "$(FPGA_VIVADO_LINUX)"
endif

export FPGA_DOCKER_IMAGE FPGA_DOCKER_INSTALL_VOLUME FPGA_DOCKER_USER_VOLUME FPGA_DOCKER_SETTINGS FPGA_DOCKER_MAC_ADDRESS FPGA_LICENSE_FILE

FLOW_ARGS = PROJECT="$(FPGA_PROJECT)" TOP="$(FPGA_TOP)" PART="$(FPGA_PART)" RTL_DIR="$(FPGA_RTL_DIR)" PARAMETER_DIR="$(FPGA_PARAMETER_DIR)" WRAPPER_DIR="$(FPGA_WRAPPER_DIR)" XDC_DIR="$(FPGA_XDC_DIR)" CORE_XDC="$(FPGA_CORE_XDC)" CLOCK_PORT="$(FPGA_CLOCK_PORT)" CLOCK_PERIOD_NS="$(FPGA_CLOCK_PERIOD_NS)" THREADS="$(FPGA_THREADS)" PHYS_OPT="$(FPGA_PHYS_OPT)" FAIL_TIMING="$(FPGA_FAIL_TIMING)"
FLOW_ARGS += CLOCKING="$(FPGA_CLOCKING)" CLOCK_INPUT_MHZ="$(CLOCK_INPUT_MHZ)" CLOCK_OUTPUT_MHZ="$(CLOCK_OUTPUT_MHZ)" CLOCK_PRIMITIVE="$(CLOCK_PRIMITIVE)"
FLOW_ARGS += PROFILE="$(FPGA_PROFILE)" MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" VERIFICATION_ID="$(FPGA_VERIFICATION_ID)"
FLOW_ARGS += ASYNC_IO_TCL="$(FPGA_ASYNC_IO_TCL)"
BITSTREAM = $(FPGA_BUILD_ROOT)/board/$(FPGA_PROJECT).bit

# $(call RUN_FLOW,stage,output-subdirectory,synthesis-mode)
define RUN_FLOW
	mkdir -p "$(FPGA_BUILD_ROOT)/$(2)"
	@log="$(FPGA_BUILD_ROOT)/$(2)/vivado.log"; message_dir="$(FPGA_MESSAGE_DIR)"; \
	rm -f "$$log"; \
	if $(VIVADO_COMMAND) -mode batch -log "$$log" -nojournal -source "$(VIVADO_DIR)/scripts/flow.tcl" -tclargs FLOW="$(1)" MODE="$(3)" BUILD_DIR="$(FPGA_BUILD_ROOT)/$(2)" $(FLOW_ARGS); then status=0; else status=$$?; fi; \
	if "$(VIVADO_DIR)/scripts/collect_messages.sh" "$$log" "$$message_dir"; then :; else collector_status=$$?; \
		printf 'Failed to collect Vivado messages from %s\n' "$$log" >&2; \
		if [ "$$status" -eq 0 ]; then exit "$$collector_status"; fi; \
	fi; \
	printf 'Vivado messages: %s\n' "$$message_dir"; \
	exit $$status
endef

.PHONY: project synth build clock-sim program reports gui clean

project:
	$(call RUN_FLOW,project,ooc,out_of_context)

synth:
	$(call RUN_FLOW,synth,ooc,out_of_context)

# Always use normal top-level synthesis when producing a board bitstream.
build:
	$(call RUN_FLOW,build,board,default)

# Vendor behavioral simulation of the emitted board top, including the real PLL.
clock-sim:
	$(call RUN_FLOW,clock-sim,clock-sim,default)

# Programming deliberately has no implicit rebuild here; fpga-program orders it.
program:
	test -f "$(BITSTREAM)" || { echo "Missing bitstream: $(BITSTREAM). Run make fpga-build first."; exit 1; }
ifeq ($(OS),Windows_NT)
	$(VIVADO_COMMAND) -mode batch -log "$(FPGA_BUILD_ROOT)/board/program.log" -nojournal -source "$(VIVADO_DIR)/scripts/program.tcl" -tclargs BITSTREAM="$(BITSTREAM)" HW_SERVER="$(FPGA_HW_SERVER)" HW_TARGET="$(FPGA_HW_TARGET)" HW_DEVICE="$(FPGA_HW_DEVICE)"
else ifeq ($(shell uname -s),Darwin)
	"$(FPGA_OPENFPGALOADER)" $(FPGA_OPENFPGALOADER_ARGS) "$(BITSTREAM)"
else
	$(VIVADO_COMMAND) -mode batch -log "$(FPGA_BUILD_ROOT)/board/program.log" -nojournal -source "$(VIVADO_DIR)/scripts/program.tcl" -tclargs BITSTREAM="$(BITSTREAM)" HW_SERVER="$(FPGA_HW_SERVER)" HW_TARGET="$(FPGA_HW_TARGET)" HW_DEVICE="$(FPGA_HW_DEVICE)"
endif

reports:
	if test -d "$(FPGA_BUILD_ROOT)"; then find "$(FPGA_BUILD_ROOT)" -type f \( -name '*.rpt' -o -name '*.log' \); else echo "No reports yet: $(FPGA_BUILD_ROOT)"; fi

gui:
	@xpr="$$(find "$(FPGA_BUILD_ROOT)" -type f -name "$(FPGA_PROJECT).xpr" -print -quit)"; \
	test -n "$$xpr" || { echo "No Vivado project found. Run make fpga-project first."; exit 1; }; \
	echo "Opening Vivado project: $$xpr"; \
	$(VIVADO_COMMAND) -mode gui "$$xpr"

# Remove all Vivado flow outputs and the latest-run message files.
clean:
	rm -rf "$(VIVADO_DIR)/build"
	rm -rf "$(VIVADO_DIR)/messages"
