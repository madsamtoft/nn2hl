include config.mk
include vivado/targets.mk

.DEFAULT_GOAL := all

# ============================================================================
# Main Workflows
# ============================================================================

.PHONY: all train-onnx reference test verify

all: train-onnx test

train-onnx:
	$(MAKE) train
	$(MAKE) extract

reference:
	$(MAKE) train-onnx
	$(MAKE) reference-only

# ============================================================================
# Training & Model Preparation
# ============================================================================

.PHONY: train extract inspect reference-only compile-model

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
	$(SBT) "runMain top.FPGATop $(QUANT_MODEL) $(PARALLELISM)"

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
	@echo "  test-model / test-nodes     Verify existing artifacts and reference vectors"
	@echo "  test-operators             Run operator suites without training"
	@echo "  test / test-single / verify  Train/extract/reference and verify a model"
	@echo "  test-all                   Operator suites, then all configured models"
	@echo "  verify-model / verify-nodes  Retrain and verify only model or nodes"
	@echo "  all (default)              train-onnx + test (may repeat training)"
	@echo "  coverage                   Run the sbt coverageTest alias"
	@echo "  fpga-project / fpga-synth / fpga-build / fpga-program"
	@echo "  fpga-program-only / fpga-reports / fpga-clean"
	@echo "  ensure-dependencies        Install shared Python requirements explicitly"
	@echo "  clean / clean-all          Remove generated outputs / also datasets"
	@echo "  Configuration: config.mk; REFERENCE_SOURCE=integer|onnx, REFERENCE_SEED=<n>"
	@echo "  Details: make -C training help; make -C extract help; docs/testing.md"

# ============================================================================
# Cleanup
# ============================================================================

.PHONY: clean clean-all

clean:
	$(RM) "$(ARTIFACTS)"/*
	$(RM) "$(VERIFICATION_DIR)"/*
	$(RM) "$(TEST_MODELS_DIR)" "$(TEST_RUN_DIR)" \
		$(foreach dir,$(BUILD_DIRS),"$(dir)")
	$(MAKE) -f "$(VIVADO_DIR)/Makefile" clean QUANT_MODEL="$(QUANT_MODEL)" PARALLELISM="$(PARALLELISM)"

clean-all: clean
	$(RM) "$(DATA_DIR)"/*
