# Isolated Shengteng Mini UART RX/echo verification

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](fpga.md) and [verification history](fpga-verification-history.md).

The native and PLL heartbeat images have physically verified FPGA-to-host TX.
This separate image tests host-to-FPGA RX before neural-network inference.
It uses the unchanged Mini XDC: W19/50 MHz, W17 RX and V17 TX. External RESET
Y19 is unused; no reset-polarity claim follows from this diagnostic.

`top.UartEchoMiniPllTop` reuses the existing ClockGenerator BlackBox and Tcl
Clocking Wizard, with a 100 MHz generated domain. PLL reset is tied inactive;
`!locked` asynchronously asserts the echo's existing-style two-flop reset
release chain. Release takes two generated-clock edges. The UARTs and FIFO
reset synchronously from that chain. The external reset pin has no fanout.

`top.UartEcho` connects the unchanged UartRx and UartTx at 100 MHz/115200 through
a **16-byte Queue**. It transfers the receiver's byte only on valid/ready and
keeps the FIFO head until TX accepts it. Payload bits are not transformed.
Framing/overrun pulses latch an internal fault and stop further transfers until
PLL reset/reconfiguration, so a receive fault cannot silently drop a byte and
continue a seemingly valid test. There is no host-readable fault register.

The FIFO supports the bounded bursts tested here, not an unlimited stream with
arbitrary baud skew and no flow control. TX's ready turnaround adds one cycle
between frames. Simulation covers 2,048 continuous real-divider bytes; the host
test limits any single submitted burst to 1,024 bytes and drains it before the
next case. Exhaustion at an accelerated divisor is also tested as a fault.

Build/simulate from the repository root, with a new output directory:

```bash
trial_dir="build/uart-echo-mini-pll-$(date +%Y%m%d-%H%M%S)"
make fpga-uart-echo-mini-pll \
  FPGA_ECHO_RTL_DIR="$trial_dir/rtl" FPGA_ECHO_BUILD_ROOT="$trial_dir/implementation"
make fpga-uart-echo-mini-pll-sim \
  FPGA_ECHO_RTL_DIR="$trial_dir/rtl" FPGA_ECHO_BUILD_ROOT="$trial_dir/implementation"
sbt -Dsimulator=verilator 'testOnly top.UartEchoSpec fpga.UartSpec'
python3 -B -m unittest discover -s tests -p test_fpga_uart_echo.py -v
```

No target programs hardware or generates model RTL. The vendor simulation uses
the complete emitted top, actual PLL, 868-cycle UART bits, phase-offset RX,
continuous varied bytes, lock-loss cancellation/FIFO flush and fresh-byte
recovery. Native simulation checks all 256 byte values repeatedly in a longer
continuous stream. The accelerated Scala tests exercise ordering, idle gaps,
fault latching, reset recovery and finite-buffer exhaustion.

`vivado/clocking/echo_async_io.tcl` checks and marks the two RX synchronizer and
two reset-release registers. Only external RX→first sampling stage, reset PRE
assertion and asynchronous TX are excepted. Both synchronizer stage-1→2 timing
paths remain enabled. Keep clock, CDC, DRC, route and timing evidence together.

## Physical test after approval

Preserve both known-good heartbeat images. Request explicit approval for the
exact echo bitstream/SHA256 before any SRAM change. Recheck JTAG, CH340 identity
and hashes; use no flash flags or jumper changes.

Before replacing the currently loaded TX-only PLL heartbeat, send a short
recognizable probe and require that the host still receives only repeated
heartbeat bytes, not the probe. This checks for an adapter/wiring loopback
that could otherwise make an echo test appear to verify FPGA RX:

```bash
python3 scripts/fpga_uart_echo.py --port /dev/cu.usbserial-140 \
  --heartbeat-control --control-seconds 2.2 \
  --bitstream build/uart-heartbeat-mini-pll-20261018-141011-723537/implementation/board/uart_heartbeat_mini_pll.bit \
  --output "$trial_dir/physical-control"
```

The control transmits 16 bytes while the FPGA image has no RX logic. It passes
only with at least two complete consistent heartbeat patterns and no probe or
other bytes. It is not an echo success. Stop if the baseline is unknown or the
control fails rather than claiming independent FPGA reception.

After approved SRAM programming of the echo image reports exit 0, 100%, DONE
and ISC_DONE, run:

```bash
python3 scripts/fpga_uart_echo.py --port /dev/cu.usbserial-140 --baud 115200 \
  --bitstream "$trial_dir/implementation/board/uart_echo_mini_pll.bit" \
  --output "$trial_dir/physical-echo"
```

Use the currently enumerated CH340 port, not an assumed suffix or Digilent
endpoint. The script refuses a port without VID:PID 1A86:7523. It records 8N1,
no flow control, ECHO/ICANON disabled and the observed DTR/RTS state. It never
explicitly clears receive buffers.

The default test submits **6,192 bytes across 15 cases**: edge patterns, all
values, reverse values, a deterministic 1,024-byte burst and alternating
patterns, repeated three times. It requires pre-test silence, exact per-case
length/value equality, and no trailing traffic during 0.2-second guards.
It records partial writes correctly and preserves all observed RX, including
unexpected data. TX/RX raw binary files, UTC/monotonic events, payload manifest,
case timings and pass/fail summary are written to a new directory; historical
results are never overwritten. Host write/drain/read timestamps do not prove
wire timing, gap length or FPGA acceptance latency.

Only after both control and physical echo pass should the Mini-specific
`simple_mnist_int8` P=1 build be prepared using the existing 100 MHz architecture.
Neural-network arithmetic must remain unchanged, and its SRAM programming
requires separate approval. No model inference is established by echo success.
