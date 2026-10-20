fpga-program-only MODEL=mnist PARALLELISM=4

ls /dev/cu.*

python3 -B scripts/fpga_uart.py --model artifacts/mnist_int8/model.json --input build/uart-mnist-digits/0.hex --input-format hex --expected build/uart-mnist-digits/0.expected.hex --port /dev/cu.usbserial-1140