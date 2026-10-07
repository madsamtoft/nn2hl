include config.mk
include vivado/targets.mk

# ============================================================================
# Main Flow
# ============================================================================

.PHONY: all train-onnx train extract inspect reference reference-only compile-model
.PHONY: test test-all test-single test-model test-nodes test-operators
.PHONY: verify verify-model verify-nodes coverage
.PHONY: ensure-dependencies clean clean-all

all: train-onnx test

train-onnx: train extract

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
		--requantize-fractional-bits $(REQUANTIZE_FRACTIONAL_BITS) \
		--softmax-fractional-bits $(SOFTMAX_FRACTIONAL_BITS)

reference: train extract reference-only

compile-model:
	$(SBT) "runMain top.FPGATop $(QUANT_MODEL) $(PARALLELISM)"

# ============================================================================
# Testing
# ============================================================================

test test-all test-single test-model test-nodes test-operators: VERIFY := true

test:
ifeq ($(MODEL),all)
	$(MAKE) test-operators test-all
else
	$(MAKE) test-single MODEL=$(MODEL)
endif

test-all:
	@for model in $(MODELS); do \
		echo "============================================================"; \
		echo "Testing $$model"; \
		echo "============================================================"; \
		$(MAKE) reference test-model test-nodes MODEL=$$model || exit 1; \
	done

test-single:
	@if ! echo "$(MODELS)" | tr ' ' '\n' | grep -qx "$(MODEL)"; then \
		echo "Unknown model: $(MODEL)"; \
		echo "Available models: $(MODELS)"; \
		exit 1; \
	fi
	$(MAKE) reference test-model test-nodes MODEL=$(MODEL)

test-model: reference-only
	$(SBT) "testOnly top.ModelTopTest"

test-nodes: reference-only
	$(SBT) "testOnly generator.ModelReferenceTest"

test-operators:
	$(SBT) "testOnly operators.*"


# ============================================================================
# Verification
# ============================================================================

verify reference test-model test-nodes: VERIFY := true

verify: reference test-model test-nodes

verify-model: reference test-model

verify-nodes: reference test-nodes

# ============================================================================
# Coverage
# ============================================================================

coverage:
	$(SBT) coverageTest

# ============================================================================
# Dependencies
# ============================================================================

ensure-dependencies:
	$(PYTHON) -m pip install -r training/requirements.txt

# ============================================================================
# Cleanup
# ============================================================================

clean:
	$(RM) "$(ARTIFACTS)"/*
	$(RM) "$(VERIFICATION_DIR)"/*
	$(RM) "$(TEST_MODELS_DIR)" "$(TEST_RUN_DIR)" $(foreach dir,$(BUILD_DIRS),"$(dir)")

clean-all: clean
	$(RM) "$(DATA_DIR)"/*