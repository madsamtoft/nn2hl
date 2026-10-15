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
	$(PYTHON) -m training.train \
		--model $(MODEL) \
		--dataset $(DATASET) \
		--batch-size $(BATCH_SIZE) \
		--epochs $(EPOCHS) \
		--learning-rate $(LEARNING_RATE)

extract:
	$(PYTHON) -m training.extract \
		$(if $(strip $(ONNX_FILES)),$(ONNX_FILES),--model $(MODEL))

inspect:
	$(PYTHON) -m training.inspect_onnx --model $(MODEL)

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
	$(PYTHON) -m pip install -r training/requirements.txt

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
