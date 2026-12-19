# WSL2 FPGA UART quickstart

This is the short path from a fresh terminal to one checked UART inference on
the EmbedFire Shengteng Mini. Run Linux commands in **Ubuntu WSL2** from
`~/nn2hl`. Use the model and parallelism that match the FPGA bitstream. The
example below uses `simple_mnist_int8` at parallelism 1 and 1000000 baud.
Check that the adapter and driver support 1 Mbaud. For an existing 115200-baud
bitstream, use `--baud 115200` with Python and `UART_BAUD=115200` with Make.

## 1. Prepare Ubuntu and Python

```bash
cd ~/nn2hl
source .venv/bin/activate
python -m pip install pyserial                 # once per virtual environment
python -c "import serial; print(serial.__version__)"
```

If the model data is missing, prepare it with `make train-onnx
MODEL=simple_mnist`. This trains and extracts the model; existing
`artifacts/simple_mnist_int8/model.json` needs no preparation.

## 2. Build and program, if the board is not already programmed

Check that the FPGA part, clock, reset, UART pins and constraints match your
physical board before building. The supplied profile assumes the Shengteng Mini
with `xc7a200tfbv484-2`; see [the full Vivado guide](WSL2_VIVADO_WORKFLOW.md).
Windows Vivado's path can be set in Git-ignored `vivado/local.mk`:

```make
FPGA_VIVADO_WSL := /mnt/d/Programmer/Vivado/2026.1/Vivado/bin/vivado.bat
```

```bash
make fpga-project MODEL=simple_mnist PARALLELISM=1  # create/inspect project
make fpga-build MODEL=simple_mnist PARALLELISM=1    # route and make bitstream
make fpga-program-only MODEL=simple_mnist PARALLELISM=1  # program FPGA SRAM
```

`fpga-build` can take a long time. If the matching bitstream is already running
on the board, skip these three commands. `fpga-program-only` uses an existing
validated build; it does not build a bitstream.

## 3. Give WSL access to the USB232 adapter

Connect the board's **USB232** cable. The observed adapter is CH340
`VID:PID=1A86:7523`; Windows showed it as COM4. On Windows, install usbipd-win
once in **administrator PowerShell**:

```powershell
winget install --interactive --exact dorssel.usbipd-win
```

Open a new administrator PowerShell after installation. Find the CH340's current
BUSID; the observed `1-2` can change after reconnecting:

```powershell
usbipd list
usbipd bind --busid 1-2          # substitute the CH340 BUSID; once per device
usbipd attach --wsl --busid 1-2  # repeat after reconnect/WSL restart if needed
```

Back in Ubuntu, confirm the Linux port. The observed port was `/dev/ttyUSB0`:

```bash
python scripts/fpga_uart.py --list-ports
```

Use the port showing `USB VID:PID=1A86:7523`. Do not select a Bluetooth
`/dev/ttyS*` port by guesswork. While attached to WSL, the device is unavailable
to Windows as COM4.

## 4. Send an input and check the result

If the saved input and expected output files do not exist, generate one reference
pair from the existing model artifacts:

```bash
make reference-only MODEL=simple_mnist TEST_VECTORS=1 REFERENCE_SEED=42
```

Send the complete INT8 tensor and compare the returned bytes:

```bash
python scripts/fpga_uart.py \
  --port /dev/ttyUSB0 \
  --baud 1000000 \
  --model artifacts/simple_mnist_int8/model.json \
  --input verification/vectors/simple_mnist_int8/input_000.hex \
  --expected verification/vectors/simple_mnist_int8/output_000.hex
```

The script sends 784 input bytes and expects 10 output bytes for this model.
A matching result prints `PASS: FPGA output matches expected output`. To check
**all existing trusted vectors** without reprogramming:

```bash
make verify-uart MODEL=simple_mnist PARALLELISM=1 UART_PORT=/dev/ttyUSB0
```

Use the actual bitstream's parallelism in that command. UART has no model or
bitstream identifier, so a response alone cannot prove which image is loaded.
For another model, use its matching `MODEL`, `artifacts/<quant-model>/model.json`,
reference files and programmed bitstream.
