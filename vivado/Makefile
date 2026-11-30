# Called from the repository root: make -f vivado/Makefile synth ...
.DEFAULT_GOAL := synth
SHELL := bash
.SHELLFLAGS := -eu -o pipefail -c

VIVADO_DIR ?= vivado
include $(VIVADO_DIR)/config.mk

ifeq ($(FPGA_RUNTIME),docker)
VIVADO_COMMAND = bash "$(VIVADO_DIR)/docker/vivado-docker"
else ifeq ($(FPGA_RUNTIME),wsl)
VIVADO_COMMAND = bash "$(VIVADO_DIR)/scripts/vivado-wsl.sh" "$(FPGA_VIVADO_WSL)"
else ifeq ($(OS),Windows_NT)
VIVADO_COMMAND = MSYS2_ARG_CONV_EXCL='*' MSYS_NO_PATHCONV=1 "$(FPGA_VIVADO_WINDOWS)"
else
VIVADO_COMMAND = "$(FPGA_VIVADO_LINUX)"
endif

export FPGA_DOCKER_IMAGE FPGA_DOCKER_INSTALL_VOLUME FPGA_DOCKER_USER_VOLUME FPGA_DOCKER_SETTINGS FPGA_DOCKER_MAC_ADDRESS FPGA_LICENSE_FILE

FLOW_ARGS = PROJECT="$(FPGA_PROJECT)" TOP="$(FPGA_TOP)" PART="$(FPGA_PART)" RTL_DIR="$(FPGA_RTL_DIR)" PARAMETER_DIR="$(FPGA_PARAMETER_DIR)" WRAPPER_DIR="$(FPGA_WRAPPER_DIR)" XDC_DIR="$(FPGA_XDC_DIR)" $(if $(strip $(FPGA_CORE_XDC)),CORE_XDC="$(FPGA_CORE_XDC)") CLOCK_PORT="$(FPGA_CLOCK_PORT)" CLOCK_PERIOD_NS="$(FPGA_CLOCK_PERIOD_NS)" THREADS="$(FPGA_THREADS)" PHYS_OPT="$(FPGA_PHYS_OPT)" FAIL_TIMING="$(FPGA_FAIL_TIMING)"
FLOW_ARGS += CLOCKING="$(FPGA_CLOCKING)" CLOCK_INPUT_MHZ="$(CLOCK_INPUT_MHZ)" CLOCK_OUTPUT_MHZ="$(CLOCK_OUTPUT_MHZ)" CLOCK_PRIMITIVE="$(CLOCK_PRIMITIVE)"
FLOW_ARGS += SYNTH_THREADS="$(FPGA_SYNTH_THREADS)" IMPL_THREADS="$(FPGA_IMPL_THREADS)"
FLOW_ARGS += POST_ROUTE_PHYS_OPT="$(FPGA_POST_ROUTE_PHYS_OPT)"
FLOW_ARGS += PROFILE="$(FPGA_PROFILE)" MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" PIPELINING="$(PIPELINING)" VERIFICATION_ID="$(FPGA_VERIFICATION_ID)"
FLOW_ARGS += ASYNC_IO_TCL="$(FPGA_ASYNC_IO_TCL)" INPUT_MODE="$(FPGA_INPUT_MODE)" INPUT_CONTRACT="$(FPGA_INPUT_CONTRACT)" BAUD="$(FPGA_BAUD_RATE)" REQUANTIZE="$(REQUANTIZE_FRACTIONAL_BITS)" SOFTMAX="$(SOFTMAX_FRACTIONAL_BITS)" VERSION="$(FPGA_VERSION)" BUILD_ROOT="$(FPGA_BUILD_ROOT)"
BITSTREAM = $(FPGA_BUILD_ROOT)/board/$(FPGA_PROJECT).bit

# Each invocation keeps its own log. Content signatures, not timestamps, decide
# whether project/run outputs can be reused. Build failures invalidate acceptance.
define RUN_FLOW
	@mkdir -p "$(FPGA_BUILD_ROOT)/$(2)/logs"
	@log="$(FPGA_BUILD_ROOT)/$(2)/logs/$(1)-$$(date -u +%Y%m%dT%H%M%S)-$$$$.log"; \
	inputs="$(FPGA_BUILD_ROOT)/$(2)/requested-inputs.tcl"; \
	trap 'status=$$?; if [ "$$status" -ne 0 ] && [ "$(1)" != check ] && [ "$(1)" != gui ]; then rm -f "$(FPGA_BUILD_ROOT)/$(2)/build-receipt.txt" "$(FPGA_BUILD_ROOT)/$(2)/$(FPGA_PROJECT).bit"; fi' EXIT; \
	$(PYTHON) -m scripts.fpga_identity --project-inputs "$$inputs" --settings $(FLOW_ARGS) MODE=$(if $(filter ooc,$(2)),ooc,default) BUILD_DIR="$(FPGA_BUILD_ROOT)/$(2)"; \
	if [ "$(1)" = check ] || [ "$(1)" = gui ]; then if test -f "$(FPGA_BUILD_ROOT)/$(2)/build-receipt.txt"; then $(PYTHON) -m scripts.fpga_identity --receipt "$(FPGA_BUILD_ROOT)/$(2)" --verify-receipt; fi; fi; \
	if $(VIVADO_COMMAND) -mode $(if $(filter gui,$(1)),gui,batch) -log "$$log" -nojournal -source "$(VIVADO_DIR)/scripts/flow.tcl" -tclargs FLOW="$(1)" INPUTS="$$inputs"; then status=0; else status=$$?; fi; \
	if [ "$$status" -eq 0 ] && [ "$(1)" = build ]; then $(PYTHON) -m scripts.fpga_identity --receipt "$(FPGA_BUILD_ROOT)/$(2)"; fi; \
	if test -f "$$log"; then bash "$(VIVADO_DIR)/scripts/collect_messages.sh" "$$log" "$(FPGA_MESSAGE_DIR)" || status=1; fi; \
	echo "Vivado log: $$log"; exit $$status
endef

.PHONY: project synth ooc-synth build clock-sim program reports gui check clean
project:
	$(call RUN_FLOW,project,board)
synth: $(filter project,$(MAKECMDGOALS))
	$(call RUN_FLOW,synth,board)
ooc-synth:
	$(call RUN_FLOW,ooc-synth,ooc)
build: $(filter project synth,$(MAKECMDGOALS))
	$(call RUN_FLOW,build,board)
clock-sim:
	$(call RUN_FLOW,clock-sim,clock-sim)
check: $(filter project synth build,$(MAKECMDGOALS))
	$(call RUN_FLOW,check,board)

# Programming deliberately has no implicit rebuild here; fpga-program orders it.
program:
	test -f "$(BITSTREAM)" || { echo "Missing bitstream: $(BITSTREAM). Run make fpga-build first."; exit 1; }
	$(PYTHON) -m scripts.fpga_identity --receipt "$(FPGA_BUILD_ROOT)/board" --verify-receipt --model "$(QUANT_MODEL)" --rtl-dir "$(FPGA_RTL_DIR)" --input-mode "$(FPGA_INPUT_MODE)" $(if $(FPGA_INPUT_CONTRACT),--input-contract "$(FPGA_INPUT_CONTRACT)") --settings MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" PIPELINING="$(PIPELINING)" TOP="$(FPGA_TOP)" PART="$(FPGA_PART)" PROFILE="$(FPGA_PROFILE)" BITSTREAM_FILE="$(FPGA_PROJECT).bit"
ifeq ($(OS),Windows_NT)
	$(VIVADO_COMMAND) -mode batch -log "$(FPGA_BUILD_ROOT)/board/program.log" -nojournal -source "$(VIVADO_DIR)/scripts/program.tcl" -tclargs BITSTREAM="$(BITSTREAM)" HW_SERVER="$(FPGA_HW_SERVER)" HW_TARGET="$(FPGA_HW_TARGET)" HW_DEVICE="$(FPGA_HW_DEVICE)"
else ifeq ($(shell uname -s),Darwin)
	"$(FPGA_OPENFPGALOADER)" $(FPGA_OPENFPGALOADER_ARGS) "$(BITSTREAM)"
else ifeq ($(FPGA_RUNTIME),wsl)
	$(VIVADO_COMMAND) -mode batch -log "$(FPGA_BUILD_ROOT)/board/program.log" -nojournal -source "$(VIVADO_DIR)/scripts/program.tcl" -tclargs BITSTREAM="$(BITSTREAM)" HW_SERVER="$(FPGA_HW_SERVER)" HW_TARGET="$(FPGA_HW_TARGET)" HW_DEVICE="$(FPGA_HW_DEVICE)"
else
	$(VIVADO_COMMAND) -mode batch -log "$(FPGA_BUILD_ROOT)/board/program.log" -nojournal -source "$(VIVADO_DIR)/scripts/program.tcl" -tclargs BITSTREAM="$(BITSTREAM)" HW_SERVER="$(FPGA_HW_SERVER)" HW_TARGET="$(FPGA_HW_TARGET)" HW_DEVICE="$(FPGA_HW_DEVICE)"
endif

reports:
	if test -d "$(FPGA_BUILD_ROOT)"; then find "$(FPGA_BUILD_ROOT)" -type f \( -name '*.rpt' -o -name '*.log' \); else echo "No reports yet: $(FPGA_BUILD_ROOT)"; fi

gui: $(filter project synth build,$(MAKECMDGOALS))
	@echo "RTL: $(FPGA_RTL_DIR) PIPELINING=$(PIPELINING)"
	@echo "Vivado project: $(abspath $(FPGA_PROJECT_FILE))"
ifeq ($(FPGA_RUNTIME),docker)
	@echo "GUI launching is unavailable in the headless Docker/Colima runtime." >&2
	@echo "Validate with: make fpga-project-check MODEL=$(MODEL) QUANT_MODEL=$(QUANT_MODEL) PARALLELISM=$(PARALLELISM) FPGA_BUILD_ROOT=$(FPGA_BUILD_ROOT)" >&2
	@exit 2
else
	$(call RUN_FLOW,gui,board)
endif

# Only the selected, marked generated tree is removed. Models/references survive.
clean:
	$(PYTHON) -m scripts.fpga_identity --project-inputs unused --settings BUILD_ROOT="$(FPGA_BUILD_ROOT)" CLEAN=1
