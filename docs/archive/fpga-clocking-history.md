# Historical Pro clocking validation

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

> Archived evidence; profiles and commands below are retired. Use [Mini clocking](../fpga.md).

## Validation on 2026-10-17

Built from base revision `c38794d98f9e651cc0e38df8aa1ee67001e73b51` plus this
clocking change, using existing `simple_mnist_int8` artifacts, P=1, precision
32/24, Vivado 2026.1 build 6511674 and `xc7a200tfbv484-2`. The public
`make fpga-build FPGA_PROFILE=shengteng_pro MODEL=simple_mnist PARALLELISM=1`
completed synthesis, placement, routing and bitstream generation without
programming hardware. Routed reports are in
`vivado/build/simple_mnist_int8/p1/xc7a200tfbv484-2/ShengtengProTop/board/reports/`.

| Routed measurement | Result |
| --- | --- |
| Physical input / generated output | 20.000 ns / 10.000 ns |
| Setup WNS / TNS | +2.460 ns / 0 ns |
| Hold WHS / THS | +0.084 ns / 0 ns |
| Pulse-width worst slack / total violation | +4.500 ns / 0 ns |
| PLL / MMCM / BUFG | 1 / 0 / 2 (of 10 / 10 / 32 available) |
| Total LUT / FF | 599 / 542 |
| RAMB36 / RAMB18 / DSP | 20 / 3 / 8 |
| Active sequential clock pins checked at 100 MHz | 579 |
| No-clock / unconstrained internal endpoints | 0 / 0 |
| Fully routed nets / routing errors | 1626 / 0 |

The routed clock/reset hierarchy uses **one LUT2 and zero FFs**, plus the PLL and
two BUFGs. The LUT combines the button and lock reset requests; button polarity
on the PLL itself is absorbed into `IS_RST_INVERTED=1`. The existing two reset
release flops remain in `FPGATop`. The generated Wizard implementation itself
adds no fabric LUTs/FFs. PLL divider properties in `route_pll_properties.rpt`
confirm M=18, D=1, O=9. Clocking Wizard estimates output jitter/phase error of
175.200/161.614 ps for PLL and 162.035/164.985 ps for the separately simulated
MMCM solution, under its input-jitter assumptions. These are not measurements.

The following checks passed:

- Chisel board RTL emission, including the resource wrapper and frequency metadata.
- Vendor XSim PLL and MMCM board tests: lock/relock, output period, button reset,
  synchronous release, injected lock loss and UART idle. The repeated MMCM test
  reused its XCI and generated no IP output targets.
- Twelve existing Verilator cases in `top.UartHeartbeatSpec`, `fpga.Uart50MHzSpec`
  and `operators.ReLUTest`.
- Both P=1 `top.ModelTopTest` cases, including saved-vector equality and stalls/
  reset cancellation. Existing references require the explicit
  `-Dnn2hl.allowLegacyReferences=true` opt-in; their legacy provenance is labeled
  UNVERIFIED, and no references were regenerated.
- New Make profile/frequency/local-override coverage and native-heartbeat
  isolation with the clocked profile selected. Tcl rejects stale 100 MHz UART
  metadata requested at 125 MHz and unsupported clock primitives.
- `git diff --check`.

The broader Make tests have two pre-existing failures because training command
expectations omit `--device cpu`. Both failures were reproduced from unmodified
HEAD in an isolated temporary tree. They were left outside this clocking change.
Logs are preserved under `vivado/build/clock_validation/evidence/`.

The timing result has explicit limits. `check_timing` lists RESET/RX/TX as
intentionally asynchronous ports covered by the described exceptions; there are
no unintended internal unconstrained endpoints. The additional routed CDC report
flags **CDC-1 (Critical)** on `UART1_RX` to the unchanged first RX sampling flop,
and recognizes the reset synchronizer as CDC-9. This change does not resolve or
waive that UART CDC finding. Methodology reports **LUTAR-1** on the intentional
button/lock reset combination: a glitch can cause an extra reset assertion;
release still passes through the existing two flops. Existing RAM timing/
collision and DSP pipeline advisories remain. DRC reports no errors; its
CFGBVS/CONFIG_VOLTAGE warning also appears in the prior direct-clock build and
still requires verified board configuration-voltage information. No warnings
were suppressed or waived. Timing success is not a claim of clean CDC signoff
or physical UART/reset verification.

The bitstream is:

```text
vivado/build/simple_mnist_int8/p1/xc7a200tfbv484-2/ShengtengProTop/board/nn_simple_mnist_int8.bit
SHA256: 3553181fb260cea3a7eec7d7c1988e09151498fefb60eb1b10d00b9c8f0800d8
```

Its `.bit.sha256` sidecar records the same checksum. Additional routed pulse-width,
route-status, methodology, CDC, PLL-property and clock-layer-utilization reports
were produced by the retained
`vivado/build/clock_validation/inspect_route.tcl` checkpoint audit script.
