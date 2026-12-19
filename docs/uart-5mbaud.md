# Mini UART at 5 Mbaud

On 2026-12-18, the Mini's USB232 path could not carry the existing 5 Mbaud
image. Linux accepted 5,000,000 but programmed a divisor for **3,000,000**
nominal. The CH340 has no supported 5 Mbaud setting. A different physical
UART path is needed. No FPGA build, programming or driver change was performed.

## Host and bridge

* Linux x86-64 `7.2.15-1-omarchy`, pySerial 3.5. USB `1a86:7523`, product
  `USB Serial`, bcdDevice 2.64, full speed, appeared as
  `/dev/serial/by-id/usb-1a86_USB_Serial-if00-port0` → `/dev/ttyUSB2`.
  Sysfs showed `ch341-uart` (module `ch341`). The separate `0403:6010`
  Digilent Adept interface on ttyUSB1 used `ftdi_sio`. Enumeration does
  not establish a connection from it to the Mini UART pins.
* `scripts/fpga_verify.py` selects the CH340 ID by default. It and
  `scripts/fpga_uart.py` use pySerial, 8N1, no flow control. Linux
  pySerial uses TCGETS2/TCSETS2 and BOTHER for 5,000,000. On the device,
  pySerial reported 5,000,000 and TCGETS2 showed CBAUD 0x1000 and both
  speeds 5,000,000. Direct TCSETS2/BOTHER requests at 2, 3, 4 and 5 million
  each read back unchanged. The kernel retains the requested tty speed.
* The running module's sysfs srcversion matched `modinfo ch341` at
  `866E3346B62D966038C1184`. Disassembling the decompressed module with
  `objdump -dr` showed `ch341_set_baudrate_lcr` loading 0x2dc6c0 at
  0x257 and applying an unsigned upper bound via cmp/cmova at 0x266–268.
  This matches [Linux ch341_get_divisor](https://github.com/torvalds/linux/blob/master/drivers/usb/serial/ch341.c#L143-L226).
  The clamp is local to divisor selection. At the maximum, prescaler 3,
  fact 0 and divisor 2 give 48 MHz / (8 × 2) = 3 MHz. The faster base
  clock (fact 1) requires a divisor of at least 9. Even ignoring those
  minima, neither 6 MHz / 5 MHz nor 12 MHz / 5 MHz is an integer.
* [WCH CH340 datasheet v3C, section 2](https://datasheet.lcsc.com/lcsc/2304140030_WCH-Jiangsu-Qin-Heng-CH340C_C84681.pdf)
  specifies up to 2 Mbaud. The driver ceiling exceeds that rating.
  USB descriptors establish the family, not the package suffix or a
  guarantee of reliable 3 Mbaud operation. USB's 12 Mbit/s bus speed
  does not specify the UART clock.

TIOCGSERIAL returned zero baud_base and custom_divisor. The CH341 baud
routine does not consult the legacy setserial custom divisor. Another tty
library uses the same driver. Removing the clamp would encounter the invalid
divisor check, and libusb or a vendor driver would still need a realizable
hardware divisor. No unsupported register writes or kernel patches were tried.

## Measurements

Each run timed a pySerial write of 524,288 zero bytes through flush with
a monotonic clock. All writes completed. No replies were observed. The
last column counts payload only, excluding framing.

| Requested Mbaud | 8N1 elapsed seconds | Payload kB/s |
|---|---|---|
| 2 | 3.426288 | 153.0 |
| 3 | 2.646653, 2.646773 | 198.1 |
| 4 | 2.646991 | 198.1 |
| 5 | 2.646922, 2.647421 | 198.1 |

Repeating with one then two stop bits gave 3.4260/3.4260 s at 2,
2.6467/2.6468 s at 3 and 2.6468/2.6466 s at 5. USB scheduling, buffering
and gaps prevent a bit-time estimate from these timings. The plateau
supports the driver finding. **No electrical baud measurement was available.**
3 Mbaud predicts 333 ns per bit versus the required 200 ns.

After the probes, a single `scripts.fpga_uart` transaction at requested
5 Mbaud with `verification/vectors/mnist_int8/input_000.hex` and
`output_000.hex` sent 784 bytes and timed out after 3 s with 0/10 output
bytes (exit 1). No integrity comparison or cycle trailer was possible.
There was no reset between tests, so a partially received tensor is possible.
Reset the application before another transaction. This was a link diagnostic,
not a validated model run.

## Existing FPGA evidence

The Dec 18 12:50 programming log under
`vivado/build/mnist_int8/p16-dual/xc7a200tfbv484-2/ShengtengMiniTop/board/`
records programming `nn_mnist_int8.bit`. Its SHA-256
`e4a08a74181e103821ee6c2f7c3dd39a77558479ba85bfb8033d5540a5018a8f`
and the SHA-256 of `generated/fpga/mnist_int8/p16-dual/identity.json`
matched the build receipt. The saved SystemVerilog hash matched that
identity (100 MHz, 5,000,000 baud). The routed clock report shows a 20 ns
input and 10 ns PLL output. UartRx and UartTx reload 19 and count through
zero, giving 20 clocks per bit with zero nominal divisor error. RX uses 9
for the initial half bit. This checks the saved implementation. The raw
protocol cannot attest the currently loaded image or measure oscillator speed.

## Keep the bitstream

Use an external 3.3 V logic UART with verified 5,000,000 support in both
directions, or a buffered USB high-speed MCU bridge with an 80 MHz UART
clock, 16× oversampling and divisor 1. Check the actual board schematic
for access and isolation first. Disconnect the onboard TX driver from the
FPGA RX net before driving it. Connect common ground, adapter TX to W17
(UART1_RX) and adapter RX to V17 (UART1_TX) via accessible points. These
are package pins, not header numbers. If there are no isolation links or
accessible pads, board rework or a compatible carrier is required.

1. Scope repeated 0x55 on adapter TX and check a 200 ns bit interval.
   Loop back sustained varied binary data and compare every byte.
2. Reset the application without reprogramming. Select the new port explicitly.
   For a known matching MNIST image, use `make verify-uart MODEL=mnist UART_PORT=/dev/ttyUSBx UART_BAUD=5000000`.
3. Capture both nets during inference, check FPGA TX transitions against
   200 ns bit cells and repeat all trusted vectors. Require exact outputs,
   complete eight-byte cycle trailers and no missing, early or extra bytes.
   These replacement-path checks remain unperformed.
