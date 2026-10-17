# EmbedFire Shengteng Pro, hardware specification Rev. 1.0.1 (2024-10).
# Source/pages and revision limits: docs/fpga-uart-heartbeat.md.
# This is a separate profile: do not load alongside the legacy Mini template.
# RESET is electrically active LOW (SW2 to GND, R77 4.7k pull-up to 3V3).
# Top-level RESET must be inverted before the internal active-high reset logic.
create_clock -name sys_clk -period 20.000 [get_ports {FPGA_CLK}]

set_property -dict {PACKAGE_PIN W19 IOSTANDARD LVCMOS33} [get_ports {FPGA_CLK}]
set_property -dict {PACKAGE_PIN N15 IOSTANDARD LVCMOS33} [get_ports {RESET}]
set_property -dict {PACKAGE_PIN P17 IOSTANDARD LVCMOS33} [get_ports {UART1_RX}]
set_property -dict {PACKAGE_PIN N17 IOSTANDARD LVCMOS33} [get_ports {UART1_TX}]
