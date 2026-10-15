# Owns extraction/inspection of existing ONNX exports; never trains a model.
PROJECT_ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/..)
include $(PROJECT_ROOT)/config.mk

.DEFAULT_GOAL := extract
.PHONY: extract inspect help

# Python validates the export manifest/input set before publishing extracted data.
# No timestamp cache: ONNX and quantization metadata must be read on every run.
# Run at the repository root to preserve imports, PYTHON, and ONNX_FILES paths.
extract:
	cd "$(PROJECT_ROOT)" && $(PYTHON) -m training.extract \
		$(if $(strip $(ONNX_FILES)),$(ONNX_FILES),--model $(MODEL))

inspect:
	cd "$(PROJECT_ROOT)" && $(PYTHON) -m training.inspect_onnx --model $(MODEL)

help:
	@echo "Existing ONNX exports (make -C extract [target] [VARIABLE=value ...])"
	@echo "  extract (default)  Write model.json, parameter HEX, and operators.txt"
	@echo "  inspect            Validate and print manifest-selected ONNX models"
	@echo "  MODEL selects artifacts/<MODEL>_exports.json (default: ../config.mk)."
	@echo "  ONNX_FILES='path1.onnx path2.onnx' overrides MODEL for extraction only."
	@echo "  Paths, including ONNX_FILES and PYTHON, are repository-root relative."
	@echo "  Outputs are alongside each ONNX file in a directory with its stem."
	@echo "  Missing exports fail without training; prepare with root train-onnx."
	@echo "  Shared environment setup (repository root): make ensure-dependencies"
