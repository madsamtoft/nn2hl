# ============================================================================
# Platform
# ============================================================================

ifeq ($(OS),Windows_NT)
    PYTHON ?= .venv/Scripts/python.exe
    RM := powershell -NoProfile -Command "& { Remove-Item -Recurse -Force -ErrorAction SilentlyContinue -Exclude .gitkeep -Path $$args }"
else
    UNAME_S := $(shell uname -s)
    PYTHON ?= $(if $(filter Darwin,$(UNAME_S)),python3,.venv/bin/python)
    RM := rm -rf
endif

# ============================================================================
# Model Configuration
# ============================================================================

MODELS := simple_mnist mlp denoising_cnn gan

MODEL         ?= simple_mnist
QUANT_MODEL   ?= $(if $(filter gan,$(MODEL)),gan_generator_int8,$(MODEL)_int8)
DATASET       ?= mnist
ONNX_FILES    ?=

BATCH_SIZE    ?= 64
EPOCHS        ?= 5
LEARNING_RATE ?= 1e-3

TEST_VECTORS ?= 1
PARALLELISM  ?= 4

# ============================================================================
# Directories
# ============================================================================

ARTIFACTS        := artifacts
DATA_DIR         := data
TEST_MODELS_DIR  := src/test/resources/models
TEST_RUN_DIR     := test_run_dir
VERIFICATION_DIR := verification/vectors

BUILD_DIRS := target project/target project/project/target generated

# ============================================================================
# Tools
# ============================================================================

SBT := sbt \
	-J-Xms256m \
	-J-Xmx1G \
	-Dmodel=$(QUANT_MODEL) \
	-Dtests=$(TEST_VECTORS) \
	-Dparallelism=$(PARALLELISM)

# ============================================================================
# FPGA
# ============================================================================

PART ?= xc7a200tfbv484-1

# ============================================================================
# Main Flow
# ============================================================================

.PHONY: all train-onnx train extract inspect reference reference-only compile-model
.PHONY: test test-all test-single test-model test-nodes test-operators
.PHONY: verify verify-model verify-nodes coverage
.PHONY: ensure-dependencies clean clean-all

all: test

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
    		--tests $(TEST_VECTORS)

reference: train extract reference-only


compile-model:
	$(SBT) "runMain ModelTop $(QUANT_MODEL)"


# ============================================================================
# Testing
# ============================================================================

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

test-model:
	$(SBT) "testOnly ModelTopTest"

test-nodes:
	$(SBT) "testOnly model.ModelReferenceTest"

test-operators:
	$(SBT) "testOnly operators.*"


# ============================================================================
# Verification
# ============================================================================

verify: reference test-top test-nodes

verify-model: reference test-top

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