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
MODELS := simple_mnist mnist mlp denoising_cnn gan small_resnet

MODEL         ?= simple_mnist
QUANT_MODEL   ?= $(if $(filter %_int8,$(MODEL)),$(MODEL),$(if $(filter gan,$(MODEL)),gan_generator_int8,$(MODEL)_int8))
DATASET       ?= mnist
ONNX_FILES    ?=

BATCH_SIZE    ?= 64
EPOCHS        ?= 5
LEARNING_RATE ?= 1e-3
DEVICE        ?= cpu

# Physical workflows prepare absent references; existing cohorts are never resized.
ifneq ($(filter fpga-verify fpga-sweep,$(MAKECMDGOALS)),)
TEST_VECTORS ?= 10
REFERENCE_SEED ?= 0
endif
TEST_VECTORS ?= 1
REFERENCE_SOURCE ?= integer
REFERENCE_SEED ?=
LEGACY_REFERENCES ?= false
PARALLELISM    ?= 1
DUALPORT       ?= false
PIPELINING     ?= 0
ifneq ($(PIPELINING),0)
ifneq ($(PIPELINING),1)
$(error PIPELINING must be 0 or 1)
endif
endif
VERIFY         ?= false
SIMULATOR      ?= verilator
VERILATOR_JOBS ?= 1
VERILATOR_OUTPUT_SPLIT ?= 5000

# ============================================================================
# Directories
# ============================================================================

ARTIFACTS        := artifacts
DATA_DIR         := data
TEST_MODELS_DIR  := src/test/resources/models
TEST_RUN_DIR     := test_run_dir
VERIFICATION_DIR := verification/vectors

# Cleanup ownership is fixed in scripts/clean.py; build-path overrides never
# become deletion arguments.

# ============================================================================
# Tools
# ============================================================================

# Verilator native simulation toolchain
VERILATOR_BIN_DIR := $(HOME)/.local/verilator-5.044/bin

VERILATOR_ENV = env \
    PATH="$(VERILATOR_BIN_DIR):$(PATH)" \
    CC=clang \
    CXX=clang++ \
    CXXFLAGS="-Wno-unused-command-line-argument" \
    MAKEFLAGS="CXX=clang++ CFG_CXXFLAGS_PCH_I=-include-pch CFG_GCH_IF_CLANG=.gch"


SBT = $(VERILATOR_ENV) sbt \
	-Dmodel=$(QUANT_MODEL) \
	-Dtests=$(TEST_VECTORS) \
	-Dparallelism=$(PARALLELISM) \
	-Dnn2hl.pipelining=$(PIPELINING) \
	-Dnn2hl.dualPortActivation=$(DUALPORT) \
	-Dsimulator=$(SIMULATOR) \
	-DverilatorJobs=$(VERILATOR_JOBS) \
	-DverilatorOutputSplit=$(VERILATOR_OUTPUT_SPLIT) \
	-DreferenceSource=$(REFERENCE_SOURCE) \
	-Dnn2hl.legacyReferences=$(LEGACY_REFERENCES) \
	-DrequantizeFractionalBits=$(REQUANTIZE_FRACTIONAL_BITS) \
	-DsoftmaxFractionalBits=$(SOFTMAX_FRACTIONAL_BITS) \
	-Dnn2hl.verify=$(VERIFY)

# ============================================================================
# Fixed-point precision
# ============================================================================

REQUANTIZE_FRACTIONAL_BITS ?= 32
SOFTMAX_FRACTIONAL_BITS    ?= 24
