PYTHON := python3

MODEL   ?= simple_mnist
DATASET ?= mnist

.PHONY: all train export inspect ensure-dependencies clean clean-all

all: train export inspect

train:
	$(PYTHON) training/train.py \
		--model $(MODEL) \
		--dataset $(DATASET) \

export:
	$(PYTHON) training/write_onnx.py $(MODEL)

inspect:
	$(PYTHON) training/inspect_onnx.py $(MODEL)



ensure-dependencies:
	pip install -r training/requirements.txt

clean:
	rm -rf artifacts/*

clean-all: clean
	rm -rf data/*