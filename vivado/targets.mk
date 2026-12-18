# Include this file at the end of the repository's main Makefile.
VIVADO_DIR ?= vivado
PARALLELISM ?= 1
include $(VIVADO_DIR)/config.mk

.PHONY: fpga-project fpga-synth fpga-ooc-synth fpga-build fpga-program fpga-program-only fpga-reports fpga-clean fpga-gui fpga-gui-only fpga-project-check fpga-clock-sim

fpga-project fpga-synth fpga-ooc-synth fpga-build fpga-clock-sim: compile-model
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" $(patsubst fpga-%,%,$@) QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"

# Explicit dependency edges order combined goals, including reversed goals/-j.
fpga-build: $(filter fpga-project fpga-synth,$(MAKECMDGOALS))
fpga-synth: $(filter fpga-project,$(MAKECMDGOALS))

# A recipe after the build prerequisite guarantees order, including with make -j.
ifeq ($(FPGA_REUSE_BUILD),1)
fpga-program: fpga-program-only
else
fpga-program: fpga-build
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" program QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"

endif

# Explicitly reuse the existing bitstream without regenerating or rebuilding it.
fpga-program-only:
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" program QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"

fpga-reports fpga-clean:
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" $(patsubst fpga-%,%,$@) QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"

fpga-gui: $(if $(filter fpga-build,$(MAKECMDGOALS)),fpga-build,fpga-project)
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" gui QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"

fpga-gui-only fpga-project-check: $(filter fpga-build fpga-project fpga-synth,$(MAKECMDGOALS))
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" $(if $(filter fpga-gui-only,$@),gui,check) QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)" DUALPORT="$(DUALPORT)" PIPELINING="$(PIPELINING)"


UART_PORT ?=
UART_BAUD ?= $(FPGA_BAUD_RATE)
UART_TIMEOUT ?= 30
FPGA_STAGE_TIMEOUT ?= 7200
PARALLELISMS ?= 1 2 4
FPGA_UART_SAMPLES ?=
FPGA_UART_IDENTITY ?=
FPGA_REPORT_DIR ?=
FPGA_RECOVERIES ?= 1

# Python serializes stages and holds an interprocess lock across programming/UART.
# Prevent independent root goals from racing when invoked with make -j.
ifneq ($(filter verify-uart fpga-verify fpga-verify-existing fpga-sweep,$(MAKECMDGOALS)),)
.NOTPARALLEL:
endif
.PHONY: verify-uart fpga-verify fpga-verify-existing fpga-sweep
# The runner clears Make's jobserver/override flags. Preserve selected training
# options and the Python environment for the existing preparation recipes.
fpga-verify fpga-verify-existing fpga-sweep: export PYTHON := $(PYTHON)
fpga-verify fpga-verify-existing fpga-sweep: export PIPELINING := $(PIPELINING)
fpga-verify fpga-verify-existing fpga-sweep: export DUALPORT := $(DUALPORT)
# Preserve programming connection/tool overrides after the runner clears Make flags.
fpga-verify-existing: export FPGA_RUNTIME := $(FPGA_RUNTIME)
fpga-verify-existing: export FPGA_VIVADO_LINUX := $(FPGA_VIVADO_LINUX)
fpga-verify-existing: export FPGA_VIVADO_WINDOWS := $(FPGA_VIVADO_WINDOWS)
fpga-verify-existing: export FPGA_VIVADO_WSL := $(FPGA_VIVADO_WSL)
fpga-verify-existing: export FPGA_HW_SERVER := $(FPGA_HW_SERVER)
fpga-verify-existing: export FPGA_HW_TARGET := $(FPGA_HW_TARGET)
fpga-verify-existing: export FPGA_HW_DEVICE := $(FPGA_HW_DEVICE)
fpga-verify-existing: export FPGA_OPENFPGALOADER := $(FPGA_OPENFPGALOADER)
fpga-verify fpga-sweep: export BATCH_SIZE := $(BATCH_SIZE)
fpga-verify fpga-sweep: export EPOCHS := $(EPOCHS)
fpga-verify fpga-sweep: export LEARNING_RATE := $(LEARNING_RATE)
fpga-verify fpga-sweep: export DEVICE := $(DEVICE)
verify-uart fpga-verify fpga-verify-existing fpga-sweep:
	$(PYTHON) -m scripts.fpga_verify $(if $(filter verify-uart,$@),uart,$(if $(filter fpga-verify-existing,$@),program,$(if $(filter fpga-verify,$@),verify,sweep))) \
		$(if $(filter fpga-verify-existing,$@),--build-root "$(FPGA_BUILD_ROOT)" --rtl-dir "$(FPGA_RTL_DIR)" --dualport $(DUALPORT)) \
		--input-mode $(FPGA_INPUT_MODE) $(if $(FPGA_INPUT_CONTRACT),--input-contract $(FPGA_INPUT_CONTRACT)) \
		$(if $(FPGA_UART_SAMPLES),--samples "$(FPGA_UART_SAMPLES)") $(if $(FPGA_UART_IDENTITY),--identity "$(FPGA_UART_IDENTITY)") \
		--models $(if $(filter fpga-sweep,$@),$(MODELS),$(MODEL)) \
		$(if $(filter fpga-sweep,$@),,--quant-model "$(QUANT_MODEL)") \
		--parallelisms $(if $(filter fpga-sweep,$@),$(PARALLELISMS),$(PARALLELISM)) \
		$(if $(strip $(UART_PORT)),--port "$(UART_PORT)") --baud $(UART_BAUD) \
		--timeout $(UART_TIMEOUT) --stage-timeout $(FPGA_STAGE_TIMEOUT) \
		--recoveries $(FPGA_RECOVERIES) --requantize $(REQUANTIZE_FRACTIONAL_BITS) --softmax $(SOFTMAX_FRACTIONAL_BITS) \
		$(if $(filter fpga-verify fpga-sweep,$@),--prepare-vectors $(TEST_VECTORS) --prepare-seed $(if $(strip $(REFERENCE_SEED)),$(REFERENCE_SEED),0)) \
		$(if $(strip $(FPGA_REPORT_DIR)),--report-dir "$(FPGA_REPORT_DIR)")
