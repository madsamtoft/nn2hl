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