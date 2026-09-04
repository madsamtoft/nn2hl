PYTHON ?= python3

MODEL 	      ?= simple_mnist
DATASET       ?= mnist
QAT		      ?= 1
BATCH_SIZE    ?= 64
EPOCHS     	  ?= 5
LEARNING_RATE ?= 1e-3

ARTIFACTS := artifacts

FP32_ONNX := $(ARTIFACTS)/$(MODEL).onnx
INT8_ONNX := $(ARTIFACTS)/$(MODEL)_int8.onnx

.PHONY: all train quantize inspect ensure-dependencies clean clean-all

ifeq ($(QAT),1)
all: train extract
else
all: train quantize extract
endif

train:
	$(PYTHON) training/train.py \
		--model $(MODEL) \
		--dataset $(DATASET) \
		--batch-size $(BATCH_SIZE) \
		--epochs $(EPOCHS) \
		--learning-rate $(LEARNING_RATE) \
		$(if $(filter 1,$(QAT)),--qat,)

quantize:
	$(PYTHON) training/quantize_onnx.py \
		--model $(MODEL) \
		--dataset $(DATASET)

extract:
	$(PYTHON) training/extract_onnx.py $(MODEL)_int8

inspect:
	$(PYTHON) training/inspect_onnx.py $(MODEL)_int8

ensure-dependencies:
	$(PYTHON) -m pip install -r training/requirements.txt

clean:
	rm -rf artifacts/*

clean-all: clean
	rm -rf data/*