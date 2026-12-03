# Shengteng Mini native UART heartpacket

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Historical record: diagnostic targets, harnesses and Pro profiles described here
> have been retired. Commands are preserved as evidence, not current instructions.
> Use [the Mini workflow](../fpga.md) and [verification history](../fpga.md).

The native image was physically verified on 2026-10-18: six exact patterns in
6.0013 seconds, mean host-observed interval 0.999990 s. See
`build/fpga-mini-physical-20261018-140500-505211/REPORT.md`. This verifies the tested
TX route, not external RESET or FPGA RX. The next isolated stage is the
[Mini PLL heartpacket](fpga-uart-heartpacket-mini-pll.md).

The operator identified the connected carrier's printed `升腾 Mini` label on
2026-10-18. Earlier Pro-profile silence does not test the Mini UART pin route.
The existing Pro profile and PLL/model integration remain available unchanged.

## Board evidence

The [manufacturer's board guide](https://doc.embedfire.com/fpga/must_read/zh/latest/doc/introduction_of_fpga/FPGA/ebf_fpga_shengteng/fpga_shengteng.html)
separates Mini and Pro (§3.4.3–3.4.4), identifies a separate
`升腾mini引脚绑定映射表.xlsx` (§3.2.2), and describes the Mini's TX-to-RXD and
RX-to-TXD jumper connections. Its
[selection guide](https://doc.embedfire.com/release/selection_guide/zh/latest/_downloads/cbb914a3fb08877b29d6977584f21866/selection_guide.pdf)
specifies a 50 MHz system oscillator for the Artix-7 core used by Mini.

The dedicated `vivado/boards/shengteng_mini/board.xdc` matches the operator's
original mapping and the existing `vivado/constraints/artix7_200t_mini.xdc`:

| Signal | Mini pin | Source recorded by original XDC |
| --- | --- | --- |
| FPGA_CLK | W19 | Sheet1!A3:B3 |
| RESET | Y19 | Sheet1!A99:B99 |
| UART1_RX | W17 | Sheet1!A116:B116 |
| UART1_TX | V17 | Sheet1!A117:B117 |

**Independent pin-table verification remains pending:** the manufacturer's
[product index](https://doc.embedfire.com/products/link/zh/latest/fpga/ebf_xilinx-artix7.html)
links the detailed files through Baidu; that download was inaccessible during
this investigation. The original spreadsheet itself is not in the repository.
The pins are corroborated by the operator and the retained transcription,
not freshly checked against the manufacturer workbook. Match that workbook
and actual core/carrier revision before describing the mapping as independently
verified. Reset polarity is not assumed by this diagnostic.

The original template's active 10 ns clock constraint is unsuitable for a
native 50 MHz test. The new profile uses 20 ns and lives outside the legacy
recursive constraints directory. The original template is retained intact;
never load both board maps in one implementation.

## Isolated startup and build

`top.UartHeartpacketMiniTop` reuses the existing 50 MHz/115200 UART transmitter and
heartpacket sequencer. Only its reset source differs from the Pro diagnostic.
`UartHeartpacketStartup.v` explicitly initializes a four-bit FPGA counter to zero,
holds the diagnostic in synchronous reset for 15 rising edges, then saturates
at 15 and releases reset. RESET and UART1_RX remain unused input ports for pin
identity; neither level can inhibit transmission. No PLL or model is present.
The initializer is synthesizable FPGA state, not Chisel's simulation random
initialization. See [Vivado 2026.1 UG901 initialization](https://docs.amd.com/r/en-US/ug901-vivado-synthesis/Initial-Values).

The image sends `55 aa 00 ff` immediately after startup and then every
50,000,000 clocks. UART is 8N1, 434 clocks per bit (about 8.68 µs).

```bash
trial_dir="build/uart-heartpacket-mini-$(date +%Y%m%d-%H%M%S)"
make fpga-uart-heartpacket FPGA_HEARTBEAT_PROFILE=shengteng_mini \
  FPGA_HEARTBEAT_RTL_DIR="$trial_dir/rtl" \
  FPGA_HEARTBEAT_BUILD_ROOT="$trial_dir/implementation"
```

This diagnostic selector is `FPGA_HEARTBEAT_PROFILE`, separate from the
production `FPGA_PROFILE`. It does not add a Mini production-model clock/reset
contract. The default heartpacket remains `shengteng_pro`. Each diagnostic loads
only its selected XDC, disables clock IP and supplies no parameters/wrappers.
No build target above programs hardware.

Run focused waveform regression with:

```bash
sbt -Dsimulator=verilator 'testOnly top.UartHeartpacketSpec'
python3 -B -m unittest discover -s tests -p test_uart_heartpacket_makefile.py -v
```

The Mini case starts without an external reset sequence, checks real-baud
start/data/stop waveforms and repeated bursts while RESET/RX toggle, and the Pro
case retains its reset/restart checks. Routed inspection should additionally
confirm startup FF INIT values, V17 TX, W19/20 ns clock, and no RESET/RX fanout.

Retain the implementation log, reports, source snapshots and bitstream SHA256.
Obtain explicit approval for the exact new image before SRAM programming.
Then use the existing six-second receive-only listener with the current CH340
endpoint. Record each new physical capture separately from simulation results.
