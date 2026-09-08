# ============================================================================
# Platform
# ============================================================================

ifeq ($(OS),Windows_NT)
    PLATFORM := windows
    PYTHON   ?= .venv/Scripts/python.exe
    RM       := powershell -NoProfile -Command "& { Remove-Item -Recurse -Force -ErrorAction SilentlyContinue -Exclude .gitkeep -Path $$args }"
else
    UNAME_S := $(shell uname -s)

    ifeq ($(UNAME_S),Darwin)
        PLATFORM := mac
        PYTHON   ?= python3
    else
        PLATFORM := linux
        PYTHON   ?= .venv/bin/python
    endif

    RM := rm -rf
endif

# ============================================================================
# Configuration
# ============================================================================

MODEL 	      ?= simple_mnist
DATASET       ?= mnist
QAT		      ?= 1
BATCH_SIZE    ?= 64
EPOCHS     	  ?= 5
LEARNING_RATE ?= 1e-3

ARTIFACTS := artifacts
DATA_DIR ?= data
TEST_MODELS_DIR ?= src/test/resources/models
BUILD_DIRS ?= target project/target project/project/target
TEST_RUN_DIR ?= test_run_dir

FP32_ONNX := $(ARTIFACTS)/$(MODEL).onnx
INT8_ONNX := $(ARTIFACTS)/$(MODEL)_int8.onnx
ONNX_FILES ?=


# ============================================================================
# FPGA Board
# ============================================================================

PART := xc7a200tfbv484-1

# ============================================================================
# Targets
# ============================================================================

.PHONY: all train quantize inspect ensure-dependencies clean clean-all

ifeq ($(QAT),1)
all: train extract
else
all: train quantize extract
endif

train:
	$(PYTHON) -m training.train \
		--model $(MODEL) \
		--dataset $(DATASET) \
		--batch-size $(BATCH_SIZE) \
		--epochs $(EPOCHS) \
		--learning-rate $(LEARNING_RATE) \
		$(if $(filter 1,$(QAT)),--qat,)

quantize:
	$(PYTHON) -m training.quantize_onnx \
		--model $(MODEL) \
		--dataset $(DATASET)

extract:
	$(PYTHON) $(if $(strip $(ONNX_FILES)),-m training.extraction.extract $(ONNX_FILES),-m training.extract --model $(MODEL))

inspect:
	$(PYTHON) -m training.inspect_onnx $(MODEL)_int8

coverage:
	sbt coverageTest && open target/scala-2.13/scoverage-report/index.html

ensure-dependencies:
	$(PYTHON) -m pip install -r training/requirements.txt

clean:
	$(RM) "$(ARTIFACTS)"/*
	$(RM) "$(TEST_MODELS_DIR)" "$(TEST_RUN_DIR)" $(foreach dir,$(BUILD_DIRS),"$(dir)")

clean-all: clean
	$(RM) "$(DATA_DIR)"/*
