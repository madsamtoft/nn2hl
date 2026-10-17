# Owns CPU QAT and ONNX export; extraction is a separate workflow.
PROJECT_ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/..)
include $(PROJECT_ROOT)/config.mk

.DEFAULT_GOAL := train
.PHONY: train ensure-dependencies help

# Run from the repository root: PYTHON and all relative paths keep their meaning.
# Training always performs QAT and exports the manifest consumed by extraction.
train:
	cd "$(PROJECT_ROOT)" && $(PYTHON) -m training.train \
		--model $(MODEL) \
		--dataset $(DATASET) \
		--batch-size $(BATCH_SIZE) \
		--epochs $(EPOCHS) \
		--device $(DEVICE) \
		--learning-rate $(LEARNING_RATE)

# Shared Python environment for training, extraction, and reference generation.
# Explicit setup only; workflow targets do not install dependencies implicitly.
ensure-dependencies:
	cd "$(PROJECT_ROOT)" && $(PYTHON) -m pip install -r training/requirements.txt

help:
	@echo "Training and export (make -C training [target] [VARIABLE=value ...])"
	@echo "  train (default)       CPU QAT and ONNX/weights/export-manifest generation"
	@echo "  ensure-dependencies   Install the shared training/requirements.txt"
	@echo "  Configuration: MODEL DATASET BATCH_SIZE EPOCHS LEARNING_RATE PYTHON"
	@echo "  Defaults: ../config.mk; QAT is always enabled (no QAT or LR switch)."
	@echo "  Paths, including relative PYTHON, are repository-root relative."
	@echo "  Outputs: artifacts/; datasets: data/. Extraction is a separate step."
