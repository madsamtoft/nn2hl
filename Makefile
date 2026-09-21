# ============================================================================
# Platform
# ============================================================================

ifeq ($(OS),Windows_NT)
    PYTHON ?= .venv/Scripts/python.exe
    RM := powershell -NoProfile -Command "& { Remove-Item -Recurse -Force -ErrorAction SilentlyContinue -Exclude .gitkeep -Path $$args }"
else
    UNAME_S := $(shell uname -s)

    ifeq ($(UNAME_S),Darwin)
        PYTHON ?= python3
    else
        PYTHON ?= .venv/bin/python
    endif

    RM := rm -rf
endif

# ============================================================================
# Configuration
# ============================================================================

MODEL         ?= simple_mnist
QUANT_MODEL   := $(MODEL)_int8
DATASET       ?= mnist
QAT           ?= 1
BATCH_SIZE    ?= 64
EPOCHS        ?= 5
LEARNING_RATE ?= 1e-3
TEST_VECTORS  ?= 3
OPERATOR_MACS ?= 8
ONNX_FILES    ?=

ARTIFACTS := artifacts
DATA_DIR ?= data
TEST_MODELS_DIR ?= src/test/resources/models
BUILD_DIRS ?= target project/target project/project/target generated
TEST_RUN_DIR ?= test_run_dir
VERIFICATION_DIR ?= verification/vectors

SBT := sbt -J-Xms256m -J-Xmx1G \
       	-Dmodel=$(QUANT_MODEL) \
       	-Dtests=$(TEST_VECTORS) \
       	-DoperatorMacs=$(OPERATOR_MACS)

# ============================================================================
# FPGA Board
# ============================================================================

PART := xc7a200tfbv484-1

# ============================================================================
# Targets
# ============================================================================

.PHONY: all train extract inspect reference test test-operators test-top \
		test-nodes compile-model verify verify-model verify-nodes coverage \
		ensure-dependencies clean clean-all

all:
ifneq ($(QAT),1)
	$(error all requires QAT=1; use 'make train QAT=0' for floating-point training)
endif
	$(MAKE) train
	$(MAKE) extract

compile-model:
	$(SBT) "runMain ModelTop $(QUANT_MODEL)"

train:
	$(PYTHON) -m training.train \
		--model $(MODEL) \
		--dataset $(DATASET) \
		--batch-size $(BATCH_SIZE) \
		--epochs $(EPOCHS) \
		--learning-rate $(LEARNING_RATE) \
		$(if $(filter 1,$(QAT)),--qat,)

extract:
	$(PYTHON) -m training.extract $(if $(strip $(ONNX_FILES)),$(ONNX_FILES),--model $(MODEL))

inspect:
	$(PYTHON) -m training.inspect_onnx --model $(MODEL)

reference: all
	$(PYTHON) verification/generate_reference.py \
		--model $(QUANT_MODEL) \
		--tests $(TEST_VECTORS)

test: reference
	$(SBT) test

test-operators:
	$(SBT) "testOnly operators.*"

test-top:
	$(SBT) "testOnly ModelTopTest"

test-nodes:
	$(SBT) "testOnly model.ModelReferenceTest"

verify-model: reference test-top

verify-nodes: reference test-nodes

verify: reference verify-model verify-nodes

coverage:
	sbt coverageTest

ensure-dependencies:
	$(PYTHON) -m pip install -r training/requirements.txt

clean:
	$(RM) "$(ARTIFACTS)"/*
	$(RM) "$(VERIFICATION_DIR)"/*
	$(RM) "$(TEST_MODELS_DIR)" "$(TEST_RUN_DIR)" $(foreach dir,$(BUILD_DIRS),"$(dir)")

clean-all: clean
	$(RM) "$(DATA_DIR)"/*
