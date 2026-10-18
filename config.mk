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

# `small_resnet` remains available for training, but is excluded until residual
# branches and Add are supported by the hardware execution path.
MODELS := simple_mnist mnist mlp denoising_cnn gan 

MODEL         ?= simple_mnist
QUANT_MODEL   ?= $(if $(filter %_int8,$(MODEL)),$(MODEL),$(if $(filter gan,$(MODEL)),gan_generator_int8,$(MODEL)_int8))
DATASET       ?= mnist
ONNX_FILES    ?=

BATCH_SIZE    ?= 64
EPOCHS        ?= 5
LEARNING_RATE ?= 1e-3
DEVICE        ?= cpu

TEST_VECTORS ?= 1
REFERENCE_SOURCE ?= integer
REFERENCE_SEED ?=
ALLOW_LEGACY_REFERENCES ?= false
PARALLELISM  ?= 1
VERIFY       ?= false
SIMULATOR    ?= verilator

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

SBT = sbt \
	-J-Xms256m \
	-J-Xmx1G \
	-Dmodel=$(QUANT_MODEL) \
	-Dtests=$(TEST_VECTORS) \
	-Dparallelism=$(PARALLELISM) \
	-Dsimulator=$(SIMULATOR) \
	-DreferenceSource=$(REFERENCE_SOURCE) \
	-Dnn2hl.allowLegacyReferences=$(ALLOW_LEGACY_REFERENCES) \
	-DrequantizeFractionalBits=$(REQUANTIZE_FRACTIONAL_BITS) \
	-DsoftmaxFractionalBits=$(SOFTMAX_FRACTIONAL_BITS) \
	-Dnn2hl.verify=$(VERIFY)

# ============================================================================
# FPGA
# ============================================================================

PART ?= xc7a200tfbv484-2

# ============================================================================
# Fixed-point precision
# ============================================================================

REQUANTIZE_FRACTIONAL_BITS ?= 32
SOFTMAX_FRACTIONAL_BITS    ?= 24
