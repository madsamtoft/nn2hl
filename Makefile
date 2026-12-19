ifneq ($(filter clean clean-all,$(MAKECMDGOALS)),)
# Cleanup ignores build paths. Do not expand command-line path expressions while
# exporting the environment for $(shell ...) or recipe processes (GNU Make 4.4).
unexport ARTIFACTS BUILD_DIRS TEST_MODELS_DIR TEST_RUN_DIR VERIFICATION_DIR FPGA_BUILD_ROOT FPGA_RTL_DIR VIVADO_DIR
endif

include config.mk
ifneq ($(filter clean clean-all,$(MAKECMDGOALS)),)
# Reset must also work with obsolete Vivado/local.mk settings. Never race a
# destructive reset against another goal, regardless of -j or goal order.
ifneq ($(filter-out clean clean-all,$(MAKECMDGOALS)),)
$(error Run clean/clean-all separately from other goals)
endif
.NOTPARALLEL:
else
include vivado/targets.mk
endif

.DEFAULT_GOAL := all

# Explicit test workflows share sbt/simulator outputs. Bound host processes even
# under make -j; PARALLELISM still selects model hardware lanes independently.
ifneq ($(filter test test-all test-single test-model test-nodes test-operators verify verify-model verify-nodes coverage,$(MAKECMDGOALS)),)
.NOTPARALLEL:
endif

# ============================================================================
# Main Workflows
# ============================================================================

.PHONY: all train-onnx reference test verify

all: train-onnx test

train-onnx:
	$(MAKE) train
	$(MAKE) extract

reference:
ifeq ($(REFERENCE_PREPARE_ONLY),1)
	$(MAKE) reference-only
else
	$(MAKE) train-onnx
	$(MAKE) reference-only
endif

# ============================================================================
# Training & Model Preparation
# ============================================================================

.PHONY: train extract inspect reference-only compile-model check-dualport

# Preparation does not elaborate hardware. Validate the selected layout only
# for compilation/model simulation, including configurations in physical sweeps.
compile-model test-model test-nodes: check-dualport
check-dualport:
	@if [ "$(DUALPORT):$(PARALLELISM)" = "1:1" ]; then \
		echo "DUALPORT=1 requires power-of-two PARALLELISM>=2" >&2; exit 1; \
	fi

train:
	$(MAKE) -C training train

extract:
	$(MAKE) -C extract extract

inspect:
	$(MAKE) -C extract inspect

reference-only:
	$(PYTHON) verification/generate_reference.py \
		--model $(QUANT_MODEL) \
		--tests $(TEST_VECTORS) \
		--reference-source $(REFERENCE_SOURCE) \
		$(if $(strip $(REFERENCE_SEED)),--seed $(REFERENCE_SEED)) \
		--requantize-fractional-bits $(REQUANTIZE_FRACTIONAL_BITS) \
		--softmax-fractional-bits $(SOFTMAX_FRACTIONAL_BITS)

compile-model:
	@if $(PYTHON) -m scripts.fpga_identity $(RTL_IDENTITY_ARGS) --check >/dev/null 2>&1; then \
		echo "Reusing RTL: $(FPGA_RTL_DIR)"; \
	else \
		if PYTHON="$(PYTHON)" $(SBT) "runMain top.$(FPGA_TOP) $(QUANT_MODEL) $(PARALLELISM) $(CLOCK_OUTPUT_MHZ) $(FPGA_BAUD_RATE) $(FPGA_RTL_DIR) $(FPGA_INPUT_MODE) $(FPGA_INPUT_CONTRACT)" && \
			$(PYTHON) -m scripts.fpga_identity $(RTL_IDENTITY_ARGS); then :; \
		else rm -f "$(FPGA_BUILD_ROOT)/board/build-receipt.txt"; exit 1; fi; \
	fi

RTL_IDENTITY_ARGS = --model "$(QUANT_MODEL)" --parallelism $(PARALLELISM) --dualport $(DUALPORT) --pipelining $(PIPELINING) --rtl-dir "$(FPGA_RTL_DIR)" --baud $(FPGA_BAUD_RATE) --requantize $(REQUANTIZE_FRACTIONAL_BITS) --softmax $(SOFTMAX_FRACTIONAL_BITS) --input-mode $(FPGA_INPUT_MODE) $(if $(FPGA_INPUT_CONTRACT),--input-contract $(FPGA_INPUT_CONTRACT))

# ============================================================================
# Individual Tests
# ============================================================================

.PHONY: test-model test-nodes test-operators

test-model test-nodes test-operators: VERIFY := true

test-model:
	$(SBT) "testOnly top.ModelTopTest"

test-nodes:
	$(SBT) "testOnly generator.ModelReferenceTest"

test-operators:
	$(SBT) "testOnly operators.*"

# ============================================================================
# Test Workflows
# ============================================================================

.PHONY: test test-all test-single check-model

test:
ifeq ($(MODEL),all)
	$(MAKE) test-all
else
	$(MAKE) test-single
endif

test-all:
	$(MAKE) test-operators
	@set -e; \
	for model in $(MODELS); do \
		echo "========================================"; \
		echo "Testing $$model"; \
		echo "========================================"; \
		$(MAKE) test-single MODEL=$$model; \
	done

check-model:
	@if ! printf '%s\n' $(MODELS) | grep -Fxq "$(MODEL)"; then \
		echo "Unknown model: $(MODEL)"; \
		echo "Available models: $(MODELS)"; \
		exit 1; \
	fi

test-single: check-model
	$(MAKE) reference
	$(MAKE) test-model
	$(MAKE) test-nodes

# ============================================================================
# Verification Workflows
# ============================================================================

.PHONY: verify verify-model verify-nodes

verify: test-single

verify-model:
	$(MAKE) reference
	$(MAKE) test-model

verify-nodes:
	$(MAKE) reference
	$(MAKE) test-nodes

# ============================================================================
# Coverage
# ============================================================================

.PHONY: coverage

coverage:
	$(SBT) coverageTest

# ============================================================================
# Dependencies
# ============================================================================

.PHONY: ensure-dependencies

ensure-dependencies:
	$(MAKE) -C training ensure-dependencies

# ============================================================================
# Discoverability
# ============================================================================

.PHONY: help

help:
	@echo "Project workflows (make <target> [VARIABLE=value ...])"
	@echo "  train / extract / inspect  Train/export, extract existing ONNX, or inspect"
	@echo "  train-onnx                 Train/export, then extract (ordered)"
	@echo "  reference                  Train/extract, then generate reference vectors"
	@echo "  reference-only             Generate references from existing artifacts"
	@echo "  compile-model              Generate FPGA RTL from existing artifacts"
	@echo "  PIPELINING=0|1             Automatic architectural pipelining (default 0)"
	@echo "  DUALPORT=0|1               Dual-port activation RAM and paired Conv parameter ROMs (default 0, requires P>=2 when enabled)"
	@echo "  test-model / test-nodes     Verify existing artifacts and reference vectors"
	@echo "  test-operators             Run operator suites without training"
	@echo "  test / test-single / verify  Train/extract/reference and verify a model"
	@echo "  test-all                   Operator suites, then all configured models"
	@echo "  verify-model / verify-nodes  Retrain and verify only model or nodes"
	@echo "  all (default)              train-onnx + test (may repeat training)"
	@echo "  coverage                   Run the sbt coverageTest alias"
	@echo "  fpga-project / fpga-synth / fpga-ooc-synth / fpga-build / fpga-program"
	@echo "  fpga-program-only / fpga-reports / fpga-clean"
	@echo "  fpga-gui / fpga-gui-only   Open selected project / require existing project"
	@echo "  fpga-project-check         Reopen and validate selected project headlessly"
	@echo "  fpga-clock-sim             Mini vendor PLL/reset simulation"
	@echo "  verify-uart                Verify the programmed Mini against all trusted vectors"
	@echo "  fpga-verify                Prepare missing data, build, program SRAM and verify"
	@echo "  fpga-verify-existing       Program existing bitstream and verify existing vectors"
	@echo "  fpga-sweep                 Prepare each model, then sequential MODELS x PARALLELISMS"
	@echo "  TEST_VECTORS=10 REFERENCE_SEED=0  Physical preparation defaults; verify all existing vectors"
	@echo "  UART_PORT=<port> UART_BAUD=1000000 FPGA_REPORT_DIR=build/<new-run>"
	@echo "  FPGA_RECOVERIES=1          Bounded SRAM reloads after UART faults (full workflows)"
	@echo "  ensure-dependencies        Install shared Python requirements explicitly"
	@echo "  clean / clean-all          Reset ALL generated models/references/builds / also datasets"
	@echo "  Configuration: config.mk; REFERENCE_SOURCE=integer|onnx, REFERENCE_SEED=<n>"
	@echo "  Details: make -C training help; make -C extract help; docs/testing.md"

# ============================================================================
# Cleanup
# ============================================================================

.PHONY: clean clean-all

clean:
	@echo "Reset ALL models/references, RTL/parameter partitions, Scala/simulation outputs, FPGA builds/reports and project caches; preserve tracked files, READMEs and tools; $(if $(filter clean-all,$(MAKECMDGOALS)),remove datasets,preserve datasets)."
	python3 -B scripts/clean.py $(if $(filter clean-all,$(MAKECMDGOALS)),--datasets)

clean-all: clean
