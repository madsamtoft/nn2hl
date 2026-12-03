# Standalone UART heartpacket diagnostic

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](../fpga.md) and [verification history](../fpga.md).

Board identity update (2026-10-18): the operator now identifies the connected
carrier as **Shengteng Mini**. This page describes the retained **Pro** image;
use the separate [Mini diagnostic](fpga-uart-heartpacket-mini.md) for the Mini pin
mapping and startup without external RESET. Earlier Pro captures are historical
evidence and do not verify the Mini UART route.

`top.UartHeartpacketTop` is a temporary, isolated TX diagnostic. It reuses
`fpga.UartTx`, the production top's active-high asynchronous-assert/two-flop
reset release internally, with an active-low board-reset conversion, and the
separate `vivado/boards/shengteng_pro/board.xdc` profile:

| Signal | Package pin | Contract |
| --- | --- | --- |
| FPGA_CLK | W19 | 50 MHz, 20 ns XDC clock |
| RESET | N15 | Active low; must be high to run |
| UART1_TX | N17 | 115200/8N1, idle high |
| UART1_RX | P17 | Retained for the Pro XDC; unused |

The top sends `55 aa 00 ff` immediately after reset releases, then every
50,000,000 clocks (one second at 50 MHz). The existing transmitter uses
434 clocks/bit, approximately 8.68 microseconds/bit; a four-byte burst takes
approximately 347 microseconds. RX level/activity cannot inhibit transmission.
There is no model, input tensor, parameter memory, UART receiver or tensor bridge.
Production `FPGATop` and the existing neural-network RTL/bitstreams are unchanged.

FPGA configuration initializes the diagnostic's registers, including the reset
release flops and the pending first burst. RESET held low suppresses all
heartpackets. An SRAM image is volatile: after removing power, this diagnostic
must be configured again before it can emit a heartpacket. No flash change is
needed or performed by the build.

## Board evidence and scope

The vendor-authored [Shengteng Pro hardware specification Rev. 1.0.1 (2024-10),
public mirror](https://www.scribd.com/document/941685325/) identifies clock and
UART pins on printed pp. 16–17 and 45, and reset/key pins on p. 47. Figure
3.4-30 shows SW2 grounding RESET, a 4.7 kΩ R77 pull-up to 3.3 V and a 1 kΩ
R78 series resistor. Therefore this board-reset signal is active low.
V17/W17 are KEY1/KEY2, not UART. Confirm the carrier/core-board markings match
this document before programming; document revision is not a measured PCB revision.

The old selected XDC explicitly identifies itself as a Mini mapping. Its old
100 MHz constraint and Y19/W17/V17 assignments are preserved as historical
evidence, but are not loaded by this heartpacket target. The new Pro profile is
outside the old recursively loaded constraint directory, preventing both maps
from being applied together.

Both UART implementations accept a clock-frequency parameter. The heartpacket
now supplies 50 MHz to UartTx; `fpga.UartSpec` verifies UartRx at the same
frequency/divisor. No UART core arithmetic or FSM changes are required.
The legacy model FPGATop remains 100 MHz/active-high by default. Do not combine
its old RTL with this Pro XDC. The maintained model-board integration is
`FPGA_PROFILE=shengteng_pro`: its PLL accepts 50 MHz, supplies 100 MHz to the
model/UART and converts active-low RESET. See [FPGA clocking](../fpga.md).
This native-clock diagnostic target does not regenerate that model RTL.

## Simulation and build

Run from the repository root:

```bash
sbt -Dsimulator=verilator 'testOnly top.UartHeartpacketSpec fpga.UartSpec'
python3 -B -m unittest discover -s tests -p test_fpga_uart_listen.py -v
python3 -B -m unittest discover -s tests -p test_uart_heartpacket_makefile.py -v

trial_dir="build/uart-heartpacket-$(date +%Y%m%d-%H%M%S)"
make fpga-uart-heartpacket FPGA_HEARTBEAT_BUILD_ROOT="$trial_dir/implementation"
```

The waveform test retains the actual 50 MHz/115200 UART divisor and shortens
only the silent heartpacket period to 25,000 clocks. It checks start/data/stop
levels at bit boundaries and centers, byte order, immediate first burst,
repetition, RX independence, and reset cancellation/restart. The board emitter
always uses the default 50,000,000-clock period.

The build target elaborates only this top into
`generated/diagnostics/uart-heartpacket-shengteng-pro/`, then runs the existing normal board
implementation for `xc7a200tfbv484-2`. It explicitly supplies empty parameter
and wrapper directories. The bitstream is
`$trial_dir/implementation/board/uart_heartpacket.bit`; checkpoints, timing and DRC
reports stay beside it. Diagnostic message summaries are isolated under
`$trial_dir/implementation/messages/`. No programming target is invoked.
`FPGA_HEARTBEAT_RTL_DIR`, `FPGA_HEARTBEAT_BUILD_ROOT`, and
`FPGA_HEARTBEAT_PART` and `FPGA_HEARTBEAT_XDC_DIR` can select separate outputs/part
or a matching constraint profile when explicitly intended. Changing only XDC
does not change the diagnostic's compiled 50 MHz or active-low reset contract.

## Programming and receive-only capture

**Ask the operator to approve the exact bitstream and SHA256 before replacing
the current SRAM image.** Approval to program the earlier neural-network image
does not approve this new diagnostic image. Check the selected file's hash
against its build manifest and retain the complete programming output/status.
Only after approval:

```bash
openFPGALoader -c digilent --ftdi-serial 210357A7D00E \
  "$trial_dir/implementation/board/uart_heartpacket.bit"
```

Use no flash flags. Wait for successful exit, 100% SRAM loading and DONE status.
Then listen without sending any bytes:

```bash
python3 scripts/fpga_uart_listen.py \
  --port /dev/cu.usbserial-110 --baud 115200 --seconds 6 \
  --bitstream "$trial_dir/implementation/board/uart_heartpacket.bit" \
  --output "build/uart-heartpacket-capture-$(date +%Y%m%d-%H%M%S)"
```

The script enforces at least five seconds and refuses an existing output
directory. It writes `rx.bin`, timestamped `events.jsonl`, and `summary.json`,
with settings, raw counts and pattern offsets. It calls no UART write or buffer
clear functions. Opening a serial device may assert DTR/RTS; these states are
recorded, and their physical connections must not be assumed. File hashes do
not establish the programmed image; use the separate programming record.

Expect approximately six bursts in six seconds, depending on when the port
opens. Opening mid-burst can leave a partial sequence at either edge. The
checker requires at least two complete patterns and a consistent sequence,
allowing those partial edges. Read timestamps are host observations, with
USB/driver buffering; use a scope/logic analyzer for bit timing. No heartpacket
capture is an inference test.

## If no heartpacket is received

Keep jumpers unchanged. Use the board's verified accessible test points/header
nets corresponding to these XDC pins; do not treat BGA package names as probe
access instructions.

1. Measure RESET's static level at the FPGA-side N15 net. It must be high to run.
   A multimeter can establish a held-low reset or approximate idle voltage,
   but cannot establish reset timing or brief glitches.
2. Verify W19's 50 MHz clock with an appropriately rated scope/probe. A
   multimeter cannot establish clock presence, frequency or integrity.
3. Scope or logic-analyze the FPGA-side TX net mapped to N17. It should idle
   high and show `55 aa 00 ff` bursts roughly once per second. Decode at
   115200/8N1 and check approximately 8.68 microsecond bits. A multimeter
   cannot decode these short bursts and can read close to idle voltage even
   while the heartpacket works.
4. Compare that waveform at USB-UART RXD, with a verified common ground.

| Observation | Next conclusion/test |
| --- | --- |
| RESET low or clock absent/wrong | Resolve the measured reset/clock issue before UART logic diagnosis |
| Correct reset/clock, no FPGA TX waveform | Verify loaded diagnostic identity and actual pin mapping; then investigate FPGA-side startup/TX |
| Correct waveform at FPGA TX, absent at adapter RXD | Inspect the physical FPGA-TX-to-adapter-RXD route/ground; do not change unverified jumper positions |
| Correct waveform at RXD, no or corrupt host bytes | Check the selected serial endpoint, converter electrical levels/polarity, settings and adapter receive path |
| Repeated correct host patterns | Establishes FPGA clock/reset/TX-to-host for this image; does not establish FPGA RX or model inference |

## Earlier unsuccessful adapter loopback

The operator reports that an earlier USB-UART loopback returned **zero bytes**
instead of its transmitted payload. No separately identified raw capture of
that particular isolated-adapter experiment was found in the retained evidence;
do not confuse it with the older exact echo captures, the 107 all-zero bytes,
or the recent full-model zero-byte responses.

If that experiment truly isolated the adapter from the FPGA, joined the
adapter's own verified TXD and RXD nets, used the correct serial endpoint and
115200/8N1/no-flow-control, and confirmed the host write, it failed to establish
even the adapter's transmit-to-receive path. That makes endpoint selection,
adapter RXD/TXD mapping, the loopback connection, levels/ground or adapter
failure independent candidates; it is not evidence against neural-network
arithmetic. Without those setup measurements, the result cannot localize a
defect or prove the adapter is broken.

The heartpacket can now test the adapter's receive side without depending on
adapter TX or FPGA RX. If the heartpacket waveform reaches adapter RXD correctly
but host reads remain empty, the earlier failed loopback supports prioritizing
the adapter/host path. A future intentional adapter loopback should be a
separately approved, explicitly documented isolation experiment, recording the
exact serial device, recognizable TX/RX payload and waveforms. No loopback or
jumper configuration is changed by this task.
