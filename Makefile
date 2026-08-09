PYTHON := python3

MODEL   ?= simple_mnist
DATASET ?= mnist

.PHONY: all train inspect ensure-dependencies clean clean-all

all: train inspect

train:
	$(PYTHON) training/train.py \
		--model $(MODEL) \
		--dataset $(DATASET)

inspect:
	$(PYTHON) training/inspect_onnx.py $(MODEL)

ensure-dependencies:
	pip install -r training/requirements.txt

clean:
	rm -rf artifacts/*

clean-all: clean
	rm -rf data/*