# All paths are relative to the repository root, even with make -C demonstration.
ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST)))/..)
MODEL ?= denoising_cnn
include $(ROOT)/config.mk

IMAGE ?= demonstration/denoising/4_28x28_noise.png
OUT_DIR ?= build/demonstration/$(QUANT_MODEL)/$(basename $(notdir $(IMAGE)))
RAW_HEX ?= $(OUT_DIR)/input.raw-u8.hex
INPUT_HEX ?= $(OUT_DIR)/input.quantized-i8.hex
OUTPUT_HEX ?= $(OUT_DIR)/output.hex
PIXEL_HEX ?= $(OUT_DIR)/output.raw-u8.hex
OUTPUT_PNG ?= $(OUT_DIR)/output.png
UART_PORT ?= /dev/ttyUSB0
RUN = cd "$(ROOT)" && "$(PYTHON)" -B

# Each stage consumes the previous stage's file. Keep explicit groups ordered
# even under make -j, and never silently reuse a previous UART response.
.NOTPARALLEL:
.PHONY: help prepare infer render demo list-ports image-to-hex quantize-hex uart requantize-hex hex-to-image

help:
	@echo "Run make -C demonstration TARGET [VARIABLE=value ...] from the repository root."
	@echo "  prepare      Convert IMAGE to raw and quantized HEX (offline)"
	@echo "  infer        Prepare IMAGE, send it over UART and save the output vector"
	@echo "  render       Convert a saved OUTPUT_HEX to grayscale HEX and PNG (offline)"
	@echo "  demo         Run infer and render for an image-to-image model"
	@echo "  list-ports   List serial devices"
	@echo "Individual stages (paths relative to repository root)"
	@echo "  image-to-hex    IMAGE -> RAW_HEX"
	@echo "  quantize-hex    RAW_HEX -> INPUT_HEX"
	@echo "  uart            INPUT_HEX -> OUTPUT_HEX"
	@echo "  requantize-hex  OUTPUT_HEX -> PIXEL_HEX"
	@echo "  hex-to-image    PIXEL_HEX -> OUTPUT_PNG"
	@echo "MODEL=$(MODEL)  IMAGE=$(IMAGE)"
	@echo "OUT_DIR=$(OUT_DIR) (choose a fresh directory for each run)"
	@echo "UART_PORT=$(UART_PORT)  UART_BAUD=$(or $(UART_BAUD),script default)"
	@echo "Set EXPECTED_HEX for exact comparison or TRACE_DIR for a new UART capture."
	@echo "UART requires an already programmed board with matching model and baud."
	@echo "Examples"
	@echo "  make -C demonstration demo UART_PORT=/dev/ttyUSB0 OUT_DIR=build/demo/run1"
	@echo "  make -C demonstration infer MODEL=mnist IMAGE=demonstration/mnist/7_28x28_inv.png"
	@echo "  make -C demonstration render OUTPUT_HEX=demonstration/denoising/4.output.hex"
	@echo "  make -C demonstration uart MODEL=gan INPUT_HEX=demonstration/gan/noise.gan.hex OUT_DIR=build/demo/gan"

prepare: image-to-hex quantize-hex
infer: prepare uart
render: requantize-hex hex-to-image
demo: infer render

list-ports:
	$(RUN) scripts/fpga_uart.py --list-ports

image-to-hex:
	$(RUN) demonstration/image_to_hex.py --input "$(IMAGE)" --output "$(RAW_HEX)"

quantize-hex:
	$(RUN) demonstration/quantize_hex.py --model "$(QUANT_MODEL)" \
		--input "$(RAW_HEX)" --output "$(INPUT_HEX)"

uart:
	$(RUN) scripts/fpga_uart.py --model "artifacts/$(QUANT_MODEL)/model.json" \
		--port "$(UART_PORT)" $(if $(UART_BAUD),--baud "$(UART_BAUD)") \
		--input "$(INPUT_HEX)" --input-format hex --output "$(OUTPUT_HEX)" \
		$(if $(EXPECTED_HEX),--expected "$(EXPECTED_HEX)") $(if $(TRACE_DIR),--trace "$(TRACE_DIR)")

requantize-hex:
	$(RUN) demonstration/requantize_hex.py --model "$(QUANT_MODEL)" \
		--input "$(OUTPUT_HEX)" --output "$(PIXEL_HEX)"

hex-to-image:
	$(RUN) demonstration/hex_to_image.py --input "$(PIXEL_HEX)" --output "$(OUTPUT_PNG)"
