# Artix-7 200T MINI - complete supplied pin-map template
# Source: 升腾mini引脚绑定映射表.xlsx, Sheet1; earlier user XDC examples.
# The USED PINS section is the active Mini board constraint set.
# Remaining commands are a commented pin-map reference.
# Port names are case-sensitive. Rename get_ports targets to match your top module.
# Do not enable two different port names assigned to the same package pin.
# Board mappings are transcribed, not validated by Vivado or a full core-board schematic.
# LVCMOS33 is a template assumption for general I/O; verify the target bank voltage.
# HDMI TMDS entries follow the standard used in the supplied HDMI example.
# DDR3 entries and QSPI_CLK are PACKAGE_PIN references only; see README.txt.
# Timing constraints are not inferred: add the actual clock and interface timing.

# Quad-SPI configuration from supplied HDMI/camera examples
# set_property CFGBVS VCCO [current_design]
# set_property CONFIG_VOLTAGE 3.3 [current_design]
# set_property BITSTREAM.CONFIG.SPI_BUSWIDTH 4 [current_design]
# set_property CONFIG_MODE SPIx4 [current_design]
# set_property BITSTREAM.CONFIG.CONFIGRATE 50 [current_design]

#--------------------------------------------------------------------------------------------------
# USED PINS
#--------------------------------------------------------------------------------------------------

create_clock -name sys_clk -period 20.000 [get_ports {FPGA_CLK}]

set_property -dict {PACKAGE_PIN W19 IOSTANDARD LVCMOS33} [get_ports {FPGA_CLK}]
set_property -dict {PACKAGE_PIN Y19 IOSTANDARD LVCMOS33} [get_ports {RESET}]
set_property -dict {PACKAGE_PIN W17 IOSTANDARD LVCMOS33} [get_ports {UART1_RX}]
set_property -dict {PACKAGE_PIN V17 IOSTANDARD LVCMOS33} [get_ports {UART1_TX}]

#--------------------------------------------------------------------------------------------------
# ACTUAL PINS
#--------------------------------------------------------------------------------------------------

# System clock
# set_property -dict {PACKAGE_PIN W19 IOSTANDARD LVCMOS33} [get_ports {FPGA_CLK}] # Sheet1!A3:B3

# QSPI flash
# QSPI_CLK is retained as a package reference only. Confirm configuration-clock access for the exact device.
# set_property -dict {PACKAGE_PIN T19 IOSTANDARD LVCMOS33} [get_ports {QSPI_CS}] # Sheet1!A8:B8
# set_property -dict {PACKAGE_PIN L12} [get_ports {QSPI_CLK}] # Sheet1!A9:B9
# set_property -dict {PACKAGE_PIN P22 IOSTANDARD LVCMOS33} [get_ports {QSPI_IO0}] # Sheet1!A10:B10
# set_property -dict {PACKAGE_PIN R22 IOSTANDARD LVCMOS33} [get_ports {QSPI_IO1}] # Sheet1!A11:B11
# set_property -dict {PACKAGE_PIN P21 IOSTANDARD LVCMOS33} [get_ports {QSPI_IO2}] # Sheet1!A12:B12
# set_property -dict {PACKAGE_PIN R21 IOSTANDARD LVCMOS33} [get_ports {QSPI_IO3}] # Sheet1!A13:B13

# DDR3 memory - package references
# Package map only: use the matching memory-controller/IP electrical and timing constraints.
# Do not assign LVCMOS33 to this group or enable alongside duplicate controller constraints.
# set_property -dict {PACKAGE_PIN AA4} [get_ports {DDR3_A0}] # Sheet1!A18:B18
# set_property -dict {PACKAGE_PIN AB2} [get_ports {DDR3_A1}] # Sheet1!A19:B19
# set_property -dict {PACKAGE_PIN AA5} [get_ports {DDR3_A2}] # Sheet1!A20:B20
# set_property -dict {PACKAGE_PIN AB3} [get_ports {DDR3_A3}] # Sheet1!A21:B21
# set_property -dict {PACKAGE_PIN AB1} [get_ports {DDR3_A4}] # Sheet1!A22:B22
# set_property -dict {PACKAGE_PIN U2} [get_ports {DDR3_A5}] # Sheet1!A23:B23
# set_property -dict {PACKAGE_PIN W1} [get_ports {DDR3_A6}] # Sheet1!A24:B24
# set_property -dict {PACKAGE_PIN R2} [get_ports {DDR3_A7}] # Sheet1!A25:B25
# set_property -dict {PACKAGE_PIN V2} [get_ports {DDR3_A8}] # Sheet1!A26:B26
# set_property -dict {PACKAGE_PIN U3} [get_ports {DDR3_A9}] # Sheet1!A27:B27
# set_property -dict {PACKAGE_PIN Y1} [get_ports {DDR3_A10}] # Sheet1!A28:B28
# set_property -dict {PACKAGE_PIN W2} [get_ports {DDR3_A11}] # Sheet1!A29:B29
# set_property -dict {PACKAGE_PIN Y2} [get_ports {DDR3_A12}] # Sheet1!A30:B30
# set_property -dict {PACKAGE_PIN U1} [get_ports {DDR3_A13}] # Sheet1!A31:B31
# set_property -dict {PACKAGE_PIN V3} [get_ports {DDR3_A14}] # Sheet1!A32:B32
# set_property -dict {PACKAGE_PIN AA1} [get_ports {DDR3_BA0}] # Sheet1!A33:B33
# set_property -dict {PACKAGE_PIN Y3} [get_ports {DDR3_BA1}] # Sheet1!A34:B34
# set_property -dict {PACKAGE_PIN AA3} [get_ports {DDR3_BA2}] # Sheet1!A35:B35
# set_property -dict {PACKAGE_PIN T1} [get_ports {DDR3_CSN}] # Sheet1!A36:B36
# set_property -dict {PACKAGE_PIN W6} [get_ports {DDR3_RASN}] # Sheet1!A37:B37
# set_property -dict {PACKAGE_PIN U5} [get_ports {DDR3_CASN}] # Sheet1!A38:B38
# set_property -dict {PACKAGE_PIN Y4} [get_ports {DDR3_WEN}] # Sheet1!A39:B39
# set_property -dict {PACKAGE_PIN T5} [get_ports {DDR3_ODT}] # Sheet1!A40:B40
# set_property -dict {PACKAGE_PIN V4} [get_ports {DDR3_CLK0_P}] # Sheet1!A41:B41
# set_property -dict {PACKAGE_PIN W4} [get_ports {DDR3_CLK0_N}] # Sheet1!A42:B42
# set_property -dict {PACKAGE_PIN AB5} [get_ports {DDR3_CKE}] # Sheet1!A43:B43
# set_property -dict {PACKAGE_PIN R3} [get_ports {DDR3_RESET}] # Sheet1!A44:B44
# set_property -dict {PACKAGE_PIN C2} [get_ports {DDR3_D0}] # Sheet1!A45:B45
# set_property -dict {PACKAGE_PIN G1} [get_ports {DDR3_D1}] # Sheet1!A46:B46
# set_property -dict {PACKAGE_PIN A1} [get_ports {DDR3_D2}] # Sheet1!A47:B47
# set_property -dict {PACKAGE_PIN F3} [get_ports {DDR3_D3}] # Sheet1!A48:B48
# set_property -dict {PACKAGE_PIN B2} [get_ports {DDR3_D4}] # Sheet1!A49:B49
# set_property -dict {PACKAGE_PIN F1} [get_ports {DDR3_D5}] # Sheet1!A50:B50
# set_property -dict {PACKAGE_PIN B1} [get_ports {DDR3_D6}] # Sheet1!A51:B51
# set_property -dict {PACKAGE_PIN E2} [get_ports {DDR3_D7}] # Sheet1!A52:B52
# set_property -dict {PACKAGE_PIN H3} [get_ports {DDR3_D8}] # Sheet1!A53:B53
# set_property -dict {PACKAGE_PIN G3} [get_ports {DDR3_D9}] # Sheet1!A54:B54
# set_property -dict {PACKAGE_PIN H2} [get_ports {DDR3_D10}] # Sheet1!A55:B55
# set_property -dict {PACKAGE_PIN H5} [get_ports {DDR3_D11}] # Sheet1!A56:B56
# set_property -dict {PACKAGE_PIN J1} [get_ports {DDR3_D12}] # Sheet1!A57:B57
# set_property -dict {PACKAGE_PIN J5} [get_ports {DDR3_D13}] # Sheet1!A58:B58
# set_property -dict {PACKAGE_PIN K1} [get_ports {DDR3_D14}] # Sheet1!A59:B59
# set_property -dict {PACKAGE_PIN H4} [get_ports {DDR3_D15}] # Sheet1!A60:B60
# set_property -dict {PACKAGE_PIN L4} [get_ports {DDR3_D16}] # Sheet1!A61:B61
# set_property -dict {PACKAGE_PIN M3} [get_ports {DDR3_D17}] # Sheet1!A62:B62
# set_property -dict {PACKAGE_PIN L3} [get_ports {DDR3_D18}] # Sheet1!A63:B63
# set_property -dict {PACKAGE_PIN J6} [get_ports {DDR3_D19}] # Sheet1!A64:B64
# set_property -dict {PACKAGE_PIN K3} [get_ports {DDR3_D20}] # Sheet1!A65:B65
# set_property -dict {PACKAGE_PIN K6} [get_ports {DDR3_D21}] # Sheet1!A66:B66
# set_property -dict {PACKAGE_PIN J4} [get_ports {DDR3_D22}] # Sheet1!A67:B67
# set_property -dict {PACKAGE_PIN L5} [get_ports {DDR3_D23}] # Sheet1!A68:B68
# set_property -dict {PACKAGE_PIN P1} [get_ports {DDR3_D24}] # Sheet1!A69:B69
# set_property -dict {PACKAGE_PIN N4} [get_ports {DDR3_D25}] # Sheet1!A70:B70
# set_property -dict {PACKAGE_PIN R1} [get_ports {DDR3_D26}] # Sheet1!A71:B71
# set_property -dict {PACKAGE_PIN N2} [get_ports {DDR3_D27}] # Sheet1!A72:B72
# set_property -dict {PACKAGE_PIN M6} [get_ports {DDR3_D28}] # Sheet1!A73:B73
# set_property -dict {PACKAGE_PIN N5} [get_ports {DDR3_D29}] # Sheet1!A74:B74
# set_property -dict {PACKAGE_PIN P6} [get_ports {DDR3_D30}] # Sheet1!A75:B75
# set_property -dict {PACKAGE_PIN P2} [get_ports {DDR3_D31}] # Sheet1!A76:B76
# set_property -dict {PACKAGE_PIN E1} [get_ports {DDR3_DQS0_P}] # Sheet1!A77:B77
# set_property -dict {PACKAGE_PIN D1} [get_ports {DDR3_DQS0_N}] # Sheet1!A78:B78
# set_property -dict {PACKAGE_PIN K2} [get_ports {DDR3_DQS1_P}] # Sheet1!A79:B79
# set_property -dict {PACKAGE_PIN J2} [get_ports {DDR3_DQS1_N}] # Sheet1!A80:B80
# set_property -dict {PACKAGE_PIN M1} [get_ports {DDR3_DQS2_P}] # Sheet1!A81:B81
# set_property -dict {PACKAGE_PIN L1} [get_ports {DDR3_DQS2_N}] # Sheet1!A82:B82
# set_property -dict {PACKAGE_PIN P5} [get_ports {DDR3_DQS3_P}] # Sheet1!A83:B83
# set_property -dict {PACKAGE_PIN P4} [get_ports {DDR3_DQS3_N}] # Sheet1!A84:B84
# set_property -dict {PACKAGE_PIN D2} [get_ports {DDR3_DM0}] # Sheet1!A85:B85
# set_property -dict {PACKAGE_PIN G2} [get_ports {DDR3_DM1}] # Sheet1!A86:B86
# set_property -dict {PACKAGE_PIN M2} [get_ports {DDR3_DM2}] # Sheet1!A87:B87
# set_property -dict {PACKAGE_PIN M5} [get_ports {DDR3_DM3}] # Sheet1!A88:B88

# EEPROM / shared I2C
# set_property -dict {PACKAGE_PIN K19 IOSTANDARD LVCMOS33} [get_ports {I2C_SCL}] # Sheet1!A93:B93
# set_property -dict {PACKAGE_PIN J22 IOSTANDARD LVCMOS33} [get_ports {I2C_SDA}] # Sheet1!A94:B94

# Reset and keys
# set_property -dict {PACKAGE_PIN Y19 IOSTANDARD LVCMOS33} [get_ports {RESET}] # Sheet1!A99:B99
# set_property -dict {PACKAGE_PIN R16 IOSTANDARD LVCMOS33} [get_ports {KEY1}] # Sheet1!A100:B100
# set_property -dict {PACKAGE_PIN P15 IOSTANDARD LVCMOS33} [get_ports {KEY2}] # Sheet1!A101:B101
# set_property -dict {PACKAGE_PIN T20 IOSTANDARD LVCMOS33} [get_ports {KEY3}] # Sheet1!A102:B102
# set_property -dict {PACKAGE_PIN Y18 IOSTANDARD LVCMOS33} [get_ports {KEY4}] # Sheet1!A103:B103

# LEDs
# set_property -dict {PACKAGE_PIN N20 IOSTANDARD LVCMOS33} [get_ports {LED1}] # Sheet1!A108:B108
# set_property -dict {PACKAGE_PIN M20 IOSTANDARD LVCMOS33} [get_ports {LED2}] # Sheet1!A109:B109
# set_property -dict {PACKAGE_PIN N22 IOSTANDARD LVCMOS33} [get_ports {LED3}] # Sheet1!A110:B110
# set_property -dict {PACKAGE_PIN M22 IOSTANDARD LVCMOS33} [get_ports {LED4}] # Sheet1!A111:B111

# UART
# set_property -dict {PACKAGE_PIN W17 IOSTANDARD LVCMOS33} [get_ports {UART1_RX}] # Sheet1!A116:B116
# set_property -dict {PACKAGE_PIN V17 IOSTANDARD LVCMOS33} [get_ports {UART1_TX}] # Sheet1!A117:B117

# Buzzer
# set_property -dict {PACKAGE_PIN AA18 IOSTANDARD LVCMOS33} [get_ports {BEEP}] # Sheet1!A122:B122

# HDMI 1
# set_property -dict {PACKAGE_PIN D17 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX2_P}] # Sheet1!D3:E3
# set_property -dict {PACKAGE_PIN C17 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX2_N}] # Sheet1!D4:E4
# set_property -dict {PACKAGE_PIN A15 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX1_P}] # Sheet1!D5:E5
# set_property -dict {PACKAGE_PIN A16 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX1_N}] # Sheet1!D6:E6
# set_property -dict {PACKAGE_PIN C14 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX0_P}] # Sheet1!D7:E7
# set_property -dict {PACKAGE_PIN C15 IOSTANDARD TMDS_33} [get_ports {HDMI1_TX0_N}] # Sheet1!D8:E8
# set_property -dict {PACKAGE_PIN F16 IOSTANDARD TMDS_33} [get_ports {HDMI1_TXC_P}] # Sheet1!D9:E9
# set_property -dict {PACKAGE_PIN E17 IOSTANDARD TMDS_33} [get_ports {HDMI1_TXC_N}] # Sheet1!D10:E10
# set_property -dict {PACKAGE_PIN B13 IOSTANDARD LVCMOS33} [get_ports {HDMI1_CEC}] # Sheet1!D11:E11
# set_property -dict {PACKAGE_PIN F14 IOSTANDARD LVCMOS33} [get_ports {HDMI1_SCL}] # Sheet1!D12:E12
# set_property -dict {PACKAGE_PIN F13 IOSTANDARD LVCMOS33} [get_ports {HDMI1_SDA}] # Sheet1!D13:E13
# set_property -dict {PACKAGE_PIN F21 IOSTANDARD LVCMOS33} [get_ports {HDMI1_OUT_EN}] # Sheet1!D14:E14
# set_property -dict {PACKAGE_PIN C13 IOSTANDARD LVCMOS33} [get_ports {HDMI1_HPD}] # Sheet1!D15:E15

# HDMI 2
# set_property -dict {PACKAGE_PIN F18 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX2_P}] # Sheet1!D20:E20
# set_property -dict {PACKAGE_PIN E18 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX2_N}] # Sheet1!D21:E21
# set_property -dict {PACKAGE_PIN B15 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX1_P}] # Sheet1!D22:E22
# set_property -dict {PACKAGE_PIN B16 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX1_N}] # Sheet1!D23:E23
# set_property -dict {PACKAGE_PIN E16 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX0_P}] # Sheet1!D24:E24
# set_property -dict {PACKAGE_PIN D16 IOSTANDARD TMDS_33} [get_ports {HDMI2_TX0_N}] # Sheet1!D25:E25
# set_property -dict {PACKAGE_PIN A13 IOSTANDARD TMDS_33} [get_ports {HDMI2_TXC_P}] # Sheet1!D26:E26
# set_property -dict {PACKAGE_PIN A14 IOSTANDARD TMDS_33} [get_ports {HDMI2_TXC_N}] # Sheet1!D27:E27
# set_property -dict {PACKAGE_PIN D15 IOSTANDARD LVCMOS33} [get_ports {HDMI2_CEC}] # Sheet1!D28:E28
# set_property -dict {PACKAGE_PIN D14 IOSTANDARD LVCMOS33} [get_ports {HDMI2_SCL}] # Sheet1!D29:E29
# set_property -dict {PACKAGE_PIN E14 IOSTANDARD LVCMOS33} [get_ports {HDMI2_SDA}] # Sheet1!D30:E30
# set_property -dict {PACKAGE_PIN F15 IOSTANDARD LVCMOS33} [get_ports {HDMI2_OUT_EN}] # Sheet1!D31:E31
# set_property -dict {PACKAGE_PIN E13 IOSTANDARD LVCMOS33} [get_ports {HDMI2_HPD}] # Sheet1!D32:E32

# Ethernet
# set_property -dict {PACKAGE_PIN A20 IOSTANDARD LVCMOS33} [get_ports {ETH_RXD0}] # Sheet1!D37:E37
# set_property -dict {PACKAGE_PIN B21 IOSTANDARD LVCMOS33} [get_ports {ETH_RXD1}] # Sheet1!D38:E38
# set_property -dict {PACKAGE_PIN A21 IOSTANDARD LVCMOS33} [get_ports {ETH_RXD2}] # Sheet1!D39:E39
# set_property -dict {PACKAGE_PIN E21 IOSTANDARD LVCMOS33} [get_ports {ETH_RXD3}] # Sheet1!D40:E40
# set_property -dict {PACKAGE_PIN C18 IOSTANDARD LVCMOS33} [get_ports {ETH_RX_CLK}] # Sheet1!D41:E41
# set_property -dict {PACKAGE_PIN B20 IOSTANDARD LVCMOS33} [get_ports {ETH_RX_CTL}] # Sheet1!D42:E42
# set_property -dict {PACKAGE_PIN D21 IOSTANDARD LVCMOS33} [get_ports {ETH_TXD0}] # Sheet1!D43:E43
# set_property -dict {PACKAGE_PIN G21 IOSTANDARD LVCMOS33} [get_ports {ETH_TXD1}] # Sheet1!D44:E44
# set_property -dict {PACKAGE_PIN G22 IOSTANDARD LVCMOS33} [get_ports {ETH_TXD2}] # Sheet1!D45:E45
# set_property -dict {PACKAGE_PIN G15 IOSTANDARD LVCMOS33} [get_ports {ETH_TXD3}] # Sheet1!D46:E46
# set_property -dict {PACKAGE_PIN F20 IOSTANDARD LVCMOS33} [get_ports {ETH_TX_CTL}] # Sheet1!D47:E47
# set_property -dict {PACKAGE_PIN C19 IOSTANDARD LVCMOS33} [get_ports {ETH_TX_CLK}] # Sheet1!D48:E48
# set_property -dict {PACKAGE_PIN J14 IOSTANDARD LVCMOS33} [get_ports {ETH_MDC}] # Sheet1!D49:E49
# set_property -dict {PACKAGE_PIN G16 IOSTANDARD LVCMOS33} [get_ports {ETH_MDIO}] # Sheet1!D50:E50
# set_property -dict {PACKAGE_PIN F19 IOSTANDARD LVCMOS33} [get_ports {ETH_INIB}] # Sheet1!D51:E51
# set_property -dict {PACKAGE_PIN H14 IOSTANDARD LVCMOS33} [get_ports {ETH_NRST}] # Sheet1!D52:E52

# Seven-segment display
# set_property -dict {PACKAGE_PIN K18 IOSTANDARD LVCMOS33} [get_ports {DIG1}] # Sheet1!D57:E57
# set_property -dict {PACKAGE_PIN K16 IOSTANDARD LVCMOS33} [get_ports {DIG2}] # Sheet1!D58:E58
# set_property -dict {PACKAGE_PIN L16 IOSTANDARD LVCMOS33} [get_ports {DIG3}] # Sheet1!D59:E59
# set_property -dict {PACKAGE_PIN G20 IOSTANDARD LVCMOS33} [get_ports {DIG4}] # Sheet1!D60:E60
# set_property -dict {PACKAGE_PIN H20 IOSTANDARD LVCMOS33} [get_ports {DIG5}] # Sheet1!D61:E61
# set_property -dict {PACKAGE_PIN H18 IOSTANDARD LVCMOS33} [get_ports {DIG6}] # Sheet1!D62:E62
# set_property -dict {PACKAGE_PIN U22 IOSTANDARD LVCMOS33} [get_ports {LEDSD_A}] # Sheet1!D63:E63
# set_property -dict {PACKAGE_PIN P19 IOSTANDARD LVCMOS33} [get_ports {LEDSD_B}] # Sheet1!D64:E64
# set_property -dict {PACKAGE_PIN W21 IOSTANDARD LVCMOS33} [get_ports {LEDSD_C}] # Sheet1!D65:E65
# set_property -dict {PACKAGE_PIN V22 IOSTANDARD LVCMOS33} [get_ports {LEDSD_D}] # Sheet1!D66:E66
# set_property -dict {PACKAGE_PIN AB20 IOSTANDARD LVCMOS33} [get_ports {LEDSD_E}] # Sheet1!D67:E67
# set_property -dict {PACKAGE_PIN W22 IOSTANDARD LVCMOS33} [get_ports {LEDSD_F}] # Sheet1!D68:E68
# set_property -dict {PACKAGE_PIN AA20 IOSTANDARD LVCMOS33} [get_ports {LEDSD_G}] # Sheet1!D69:E69
# set_property -dict {PACKAGE_PIN AA21 IOSTANDARD LVCMOS33} [get_ports {LEDSD_DP}] # Sheet1!D70:E70

# LCD / touch
# set_property -dict {PACKAGE_PIN AA19 IOSTANDARD LVCMOS33} [get_ports {LCD_BL}] # Sheet1!D75:E75
# set_property -dict {PACKAGE_PIN V18 IOSTANDARD LVCMOS33} [get_ports {CTP_RST}] # Sheet1!D76:E76
# set_property -dict {PACKAGE_PIN V19 IOSTANDARD LVCMOS33} [get_ports {CTP_INT}] # Sheet1!D77:E77
# I2C_SDA on J22: already listed above; shared signal (Sheet1!D78:E78).
# I2C_SCL on K19: already listed above; shared signal (Sheet1!D79:E79).
# set_property -dict {PACKAGE_PIN B18 IOSTANDARD LVCMOS33} [get_ports {LCD_VS}] # Sheet1!D80:E80; shared with CN3[36]
# set_property -dict {PACKAGE_PIN E19 IOSTANDARD LVCMOS33} [get_ports {LCD_HS}] # Sheet1!D81:E81; shared with CN3[33]
# set_property -dict {PACKAGE_PIN B17 IOSTANDARD LVCMOS33} [get_ports {LCD_DE}] # Sheet1!D82:E82; shared with CN3[35]
# set_property -dict {PACKAGE_PIN D19 IOSTANDARD LVCMOS33} [get_ports {LCD_CLK}] # Sheet1!D83:E83; shared with CN3[34]
# set_property -dict {PACKAGE_PIN J16 IOSTANDARD LVCMOS33} [get_ports {LCD_R0}] # Sheet1!D84:E84; shared with CN3[6]
# set_property -dict {PACKAGE_PIN H22 IOSTANDARD LVCMOS33} [get_ports {LCD_R1}] # Sheet1!D85:E85; shared with CN3[5]
# set_property -dict {PACKAGE_PIN J17 IOSTANDARD LVCMOS33} [get_ports {LCD_R2}] # Sheet1!D86:E86; shared with CN3[8]
# set_property -dict {PACKAGE_PIN K17 IOSTANDARD LVCMOS33} [get_ports {LCD_R3}] # Sheet1!D87:E87; shared with CN3[7]
# set_property -dict {PACKAGE_PIN K14 IOSTANDARD LVCMOS33} [get_ports {LCD_R4}] # Sheet1!D88:E88; shared with CN3[10]
# set_property -dict {PACKAGE_PIN K13 IOSTANDARD LVCMOS33} [get_ports {LCD_R5}] # Sheet1!D89:E89; shared with CN3[9]
# set_property -dict {PACKAGE_PIN J21 IOSTANDARD LVCMOS33} [get_ports {LCD_R6}] # Sheet1!D90:E90; shared with CN3[12]
# set_property -dict {PACKAGE_PIN J20 IOSTANDARD LVCMOS33} [get_ports {LCD_R7}] # Sheet1!D91:E91; shared with CN3[11]
# set_property -dict {PACKAGE_PIN H19 IOSTANDARD LVCMOS33} [get_ports {LCD_G0}] # Sheet1!D92:E92; shared with CN3[14]
# set_property -dict {PACKAGE_PIN J19 IOSTANDARD LVCMOS33} [get_ports {LCD_G1}] # Sheet1!D93:E93; shared with CN3[13]
# set_property -dict {PACKAGE_PIN H15 IOSTANDARD LVCMOS33} [get_ports {LCD_G2}] # Sheet1!D94:E94; shared with CN3[18]
# set_property -dict {PACKAGE_PIN J15 IOSTANDARD LVCMOS33} [get_ports {LCD_G3}] # Sheet1!D95:E95; shared with CN3[17]
# set_property -dict {PACKAGE_PIN G18 IOSTANDARD LVCMOS33} [get_ports {LCD_G4}] # Sheet1!D96:E96; shared with CN3[20]
# set_property -dict {PACKAGE_PIN G17 IOSTANDARD LVCMOS33} [get_ports {LCD_G5}] # Sheet1!D97:E97; shared with CN3[19]
# set_property -dict {PACKAGE_PIN G13 IOSTANDARD LVCMOS33} [get_ports {LCD_G6}] # Sheet1!D98:E98; shared with CN3[22]
# set_property -dict {PACKAGE_PIN H13 IOSTANDARD LVCMOS33} [get_ports {LCD_G7}] # Sheet1!D99:E99; shared with CN3[21]
# set_property -dict {PACKAGE_PIN D22 IOSTANDARD LVCMOS33} [get_ports {LCD_B0}] # Sheet1!D100:E100; shared with CN3[24]
# set_property -dict {PACKAGE_PIN E22 IOSTANDARD LVCMOS33} [get_ports {LCD_B1}] # Sheet1!D101:E101; shared with CN3[23]
# set_property -dict {PACKAGE_PIN B22 IOSTANDARD LVCMOS33} [get_ports {LCD_B2}] # Sheet1!D102:E102; shared with CN3[26]
# set_property -dict {PACKAGE_PIN C22 IOSTANDARD LVCMOS33} [get_ports {LCD_B3}] # Sheet1!D103:E103; shared with CN3[25]
# set_property -dict {PACKAGE_PIN A19 IOSTANDARD LVCMOS33} [get_ports {LCD_B4}] # Sheet1!D104:E104; shared with CN3[30]
# set_property -dict {PACKAGE_PIN A18 IOSTANDARD LVCMOS33} [get_ports {LCD_B5}] # Sheet1!D105:E105; shared with CN3[29]
# set_property -dict {PACKAGE_PIN C20 IOSTANDARD LVCMOS33} [get_ports {LCD_B6}] # Sheet1!D106:E106; shared with CN3[32]
# set_property -dict {PACKAGE_PIN D20 IOSTANDARD LVCMOS33} [get_ports {LCD_B7}] # Sheet1!D107:E107; shared with CN3[31]

# SD card - native signal names
# set_property -dict {PACKAGE_PIN M13 IOSTANDARD LVCMOS33} [get_ports {SD_CLK}] # Sheet1!D112:E112
# set_property -dict {PACKAGE_PIN N14 IOSTANDARD LVCMOS33} [get_ports {SD_CMD}] # Sheet1!D113:E113
# set_property -dict {PACKAGE_PIN M16 IOSTANDARD LVCMOS33} [get_ports {SD_CD}] # Sheet1!D114:E114
# set_property -dict {PACKAGE_PIN L13 IOSTANDARD LVCMOS33} [get_ports {SD_D0}] # Sheet1!D115:E115
# set_property -dict {PACKAGE_PIN M15 IOSTANDARD LVCMOS33} [get_ports {SD_D1}] # Sheet1!D116:E116
# set_property -dict {PACKAGE_PIN R19 IOSTANDARD LVCMOS33} [get_ports {SD_D2}] # Sheet1!D117:E117
# set_property -dict {PACKAGE_PIN N13 IOSTANDARD LVCMOS33} [get_ports {SD_D3}] # Sheet1!D118:E118

# Single camera - spreadsheet mapping
# UNRESOLVED: spreadsheet CAM_PDN shares CN4[33]; PDF page 9 routes CAM_PDN to CN4 pin 35.
# Preserve this as the spreadsheet variant; do not treat it as verified for PDF revision V1.1.
# The dual-camera expansion-adapter example is a separate wiring configuration.
# set_property -dict {PACKAGE_PIN U17 IOSTANDARD LVCMOS33} [get_ports {CAM_PDN}] # Sheet1!G3:H3; shared with CN4[33]
# set_property -dict {PACKAGE_PIN AB18 IOSTANDARD LVCMOS33} [get_ports {CAM_RST}] # Sheet1!G4:H4; shared with CN4[37]
# set_property -dict {PACKAGE_PIN N17 IOSTANDARD LVCMOS33} [get_ports {CAM_XCLK}] # Sheet1!G5:H5; shared with CN4[35]
# set_property -dict {PACKAGE_PIN P17 IOSTANDARD LVCMOS33} [get_ports {CAM_PCLK}] # Sheet1!G6:H6; shared with CN4[36]
# set_property -dict {PACKAGE_PIN N15 IOSTANDARD LVCMOS33} [get_ports {CAM_VS}] # Sheet1!G7:H7; shared with CN4[38]
# set_property -dict {PACKAGE_PIN U18 IOSTANDARD LVCMOS33} [get_ports {CAM_HS}] # Sheet1!G8:H8; shared with CN4[34]
# set_property -dict {PACKAGE_PIN U20 IOSTANDARD LVCMOS33} [get_ports {CAM_D0}] # Sheet1!G9:H9; shared with CN4[31]
# set_property -dict {PACKAGE_PIN V20 IOSTANDARD LVCMOS33} [get_ports {CAM_D1}] # Sheet1!G10:H10; shared with CN4[32]
# set_property -dict {PACKAGE_PIN AB21 IOSTANDARD LVCMOS33} [get_ports {CAM_D2}] # Sheet1!G11:H11; shared with CN4[29]
# set_property -dict {PACKAGE_PIN AB22 IOSTANDARD LVCMOS33} [get_ports {CAM_D3}] # Sheet1!G12:H12; shared with CN4[30]
# set_property -dict {PACKAGE_PIN Y21 IOSTANDARD LVCMOS33} [get_ports {CAM_D4}] # Sheet1!G13:H13; shared with CN4[25]
# set_property -dict {PACKAGE_PIN Y22 IOSTANDARD LVCMOS33} [get_ports {CAM_D5}] # Sheet1!G14:H14; shared with CN4[26]
# set_property -dict {PACKAGE_PIN R18 IOSTANDARD LVCMOS33} [get_ports {CAM_D6}] # Sheet1!G15:H15; shared with CN4[23]
# set_property -dict {PACKAGE_PIN T18 IOSTANDARD LVCMOS33} [get_ports {CAM_D7}] # Sheet1!G16:H16; shared with CN4[24]
# set_property -dict {PACKAGE_PIN T21 IOSTANDARD LVCMOS33} [get_ports {I2C1_SCL}] # Sheet1!G17:H17; shared with CN4[21]
# set_property -dict {PACKAGE_PIN U21 IOSTANDARD LVCMOS33} [get_ports {I2C1_SDA}] # Sheet1!G18:H18; shared with CN4[22]

# CN3 expansion - physical connector numbering
# set_property -dict {PACKAGE_PIN H22 IOSTANDARD LVCMOS33} [get_ports {CN3[5]}] # Sheet1!A129:B129; shared with LCD_R1
# set_property -dict {PACKAGE_PIN J16 IOSTANDARD LVCMOS33} [get_ports {CN3[6]}] # Sheet1!C129:D129; shared with LCD_R0
# set_property -dict {PACKAGE_PIN K17 IOSTANDARD LVCMOS33} [get_ports {CN3[7]}] # Sheet1!A130:B130; shared with LCD_R3
# set_property -dict {PACKAGE_PIN J17 IOSTANDARD LVCMOS33} [get_ports {CN3[8]}] # Sheet1!C130:D130; shared with LCD_R2
# set_property -dict {PACKAGE_PIN K13 IOSTANDARD LVCMOS33} [get_ports {CN3[9]}] # Sheet1!A131:B131; shared with LCD_R5
# set_property -dict {PACKAGE_PIN K14 IOSTANDARD LVCMOS33} [get_ports {CN3[10]}] # Sheet1!C131:D131; shared with LCD_R4
# set_property -dict {PACKAGE_PIN J20 IOSTANDARD LVCMOS33} [get_ports {CN3[11]}] # Sheet1!A132:B132; shared with LCD_R7
# set_property -dict {PACKAGE_PIN J21 IOSTANDARD LVCMOS33} [get_ports {CN3[12]}] # Sheet1!C132:D132; shared with LCD_R6
# set_property -dict {PACKAGE_PIN J19 IOSTANDARD LVCMOS33} [get_ports {CN3[13]}] # Sheet1!A133:B133; shared with LCD_G1
# set_property -dict {PACKAGE_PIN H19 IOSTANDARD LVCMOS33} [get_ports {CN3[14]}] # Sheet1!C133:D133; shared with LCD_G0
# set_property -dict {PACKAGE_PIN J15 IOSTANDARD LVCMOS33} [get_ports {CN3[17]}] # Sheet1!A135:B135; shared with LCD_G3
# set_property -dict {PACKAGE_PIN H15 IOSTANDARD LVCMOS33} [get_ports {CN3[18]}] # Sheet1!C135:D135; shared with LCD_G2
# set_property -dict {PACKAGE_PIN G17 IOSTANDARD LVCMOS33} [get_ports {CN3[19]}] # Sheet1!A136:B136; shared with LCD_G5
# set_property -dict {PACKAGE_PIN G18 IOSTANDARD LVCMOS33} [get_ports {CN3[20]}] # Sheet1!C136:D136; shared with LCD_G4
# set_property -dict {PACKAGE_PIN H13 IOSTANDARD LVCMOS33} [get_ports {CN3[21]}] # Sheet1!A137:B137; shared with LCD_G7
# set_property -dict {PACKAGE_PIN G13 IOSTANDARD LVCMOS33} [get_ports {CN3[22]}] # Sheet1!C137:D137; shared with LCD_G6
# set_property -dict {PACKAGE_PIN E22 IOSTANDARD LVCMOS33} [get_ports {CN3[23]}] # Sheet1!A138:B138; shared with LCD_B1
# set_property -dict {PACKAGE_PIN D22 IOSTANDARD LVCMOS33} [get_ports {CN3[24]}] # Sheet1!C138:D138; shared with LCD_B0
# set_property -dict {PACKAGE_PIN C22 IOSTANDARD LVCMOS33} [get_ports {CN3[25]}] # Sheet1!A139:B139; shared with LCD_B3
# set_property -dict {PACKAGE_PIN B22 IOSTANDARD LVCMOS33} [get_ports {CN3[26]}] # Sheet1!C139:D139; shared with LCD_B2
# set_property -dict {PACKAGE_PIN A18 IOSTANDARD LVCMOS33} [get_ports {CN3[29]}] # Sheet1!A141:B141; shared with LCD_B5
# set_property -dict {PACKAGE_PIN A19 IOSTANDARD LVCMOS33} [get_ports {CN3[30]}] # Sheet1!C141:D141; shared with LCD_B4
# set_property -dict {PACKAGE_PIN D20 IOSTANDARD LVCMOS33} [get_ports {CN3[31]}] # Sheet1!A142:B142; shared with LCD_B7
# set_property -dict {PACKAGE_PIN C20 IOSTANDARD LVCMOS33} [get_ports {CN3[32]}] # Sheet1!C142:D142; shared with LCD_B6
# set_property -dict {PACKAGE_PIN E19 IOSTANDARD LVCMOS33} [get_ports {CN3[33]}] # Sheet1!A143:B143; shared with LCD_HS
# set_property -dict {PACKAGE_PIN D19 IOSTANDARD LVCMOS33} [get_ports {CN3[34]}] # Sheet1!C143:D143; shared with LCD_CLK
# set_property -dict {PACKAGE_PIN B17 IOSTANDARD LVCMOS33} [get_ports {CN3[35]}] # Sheet1!A144:B144; shared with LCD_DE
# set_property -dict {PACKAGE_PIN B18 IOSTANDARD LVCMOS33} [get_ports {CN3[36]}] # Sheet1!C144:D144; shared with LCD_VS
# set_property -dict {PACKAGE_PIN K22 IOSTANDARD LVCMOS33} [get_ports {CN3[37]}] # Sheet1!A145:B145
# set_property -dict {PACKAGE_PIN K21 IOSTANDARD LVCMOS33} [get_ports {CN3[38]}] # Sheet1!C145:D145

# CN4 expansion - physical connector numbering
# set_property -dict {PACKAGE_PIN M21 IOSTANDARD LVCMOS33} [get_ports {CN4[5]}] # Sheet1!A153:B153
# set_property -dict {PACKAGE_PIN L21 IOSTANDARD LVCMOS33} [get_ports {CN4[6]}] # Sheet1!C153:D153
# set_property -dict {PACKAGE_PIN L19 IOSTANDARD LVCMOS33} [get_ports {CN4[7]}] # Sheet1!A154:B154
# set_property -dict {PACKAGE_PIN L20 IOSTANDARD LVCMOS33} [get_ports {CN4[8]}] # Sheet1!C154:D154
# set_property -dict {PACKAGE_PIN M18 IOSTANDARD LVCMOS33} [get_ports {CN4[9]}] # Sheet1!A155:B155
# set_property -dict {PACKAGE_PIN L18 IOSTANDARD LVCMOS33} [get_ports {CN4[10]}] # Sheet1!C155:D155
# set_property -dict {PACKAGE_PIN N18 IOSTANDARD LVCMOS33} [get_ports {CN4[11]}] # Sheet1!A156:B156
# set_property -dict {PACKAGE_PIN N19 IOSTANDARD LVCMOS33} [get_ports {CN4[12]}] # Sheet1!C156:D156
# set_property -dict {PACKAGE_PIN L14 IOSTANDARD LVCMOS33} [get_ports {CN4[13]}] # Sheet1!A157:B157
# set_property -dict {PACKAGE_PIN L15 IOSTANDARD LVCMOS33} [get_ports {CN4[14]}] # Sheet1!C157:D157
# set_property -dict {PACKAGE_PIN P16 IOSTANDARD LVCMOS33} [get_ports {CN4[17]}] # Sheet1!A159:B159
# set_property -dict {PACKAGE_PIN R17 IOSTANDARD LVCMOS33} [get_ports {CN4[18]}] # Sheet1!C159:D159
# set_property -dict {PACKAGE_PIN P14 IOSTANDARD LVCMOS33} [get_ports {CN4[19]}] # Sheet1!A160:B160
# set_property -dict {PACKAGE_PIN R14 IOSTANDARD LVCMOS33} [get_ports {CN4[20]}] # Sheet1!C160:D160
# set_property -dict {PACKAGE_PIN T21 IOSTANDARD LVCMOS33} [get_ports {CN4[21]}] # Sheet1!A161:B161; shared with I2C1_SCL
# set_property -dict {PACKAGE_PIN U21 IOSTANDARD LVCMOS33} [get_ports {CN4[22]}] # Sheet1!C161:D161; shared with I2C1_SDA
# set_property -dict {PACKAGE_PIN R18 IOSTANDARD LVCMOS33} [get_ports {CN4[23]}] # Sheet1!A162:B162; shared with CAM_D6
# set_property -dict {PACKAGE_PIN T18 IOSTANDARD LVCMOS33} [get_ports {CN4[24]}] # Sheet1!C162:D162; shared with CAM_D7
# set_property -dict {PACKAGE_PIN Y21 IOSTANDARD LVCMOS33} [get_ports {CN4[25]}] # Sheet1!A163:B163; shared with CAM_D4
# set_property -dict {PACKAGE_PIN Y22 IOSTANDARD LVCMOS33} [get_ports {CN4[26]}] # Sheet1!C163:D163; shared with CAM_D5
# set_property -dict {PACKAGE_PIN AB21 IOSTANDARD LVCMOS33} [get_ports {CN4[29]}] # Sheet1!A165:B165; shared with CAM_D2
# set_property -dict {PACKAGE_PIN AB22 IOSTANDARD LVCMOS33} [get_ports {CN4[30]}] # Sheet1!C165:D165; shared with CAM_D3
# set_property -dict {PACKAGE_PIN U20 IOSTANDARD LVCMOS33} [get_ports {CN4[31]}] # Sheet1!A166:B166; shared with CAM_D0
# set_property -dict {PACKAGE_PIN V20 IOSTANDARD LVCMOS33} [get_ports {CN4[32]}] # Sheet1!C166:D166; shared with CAM_D1
# set_property -dict {PACKAGE_PIN U17 IOSTANDARD LVCMOS33} [get_ports {CN4[33]}] # Sheet1!A167:B167; shared with CAM_PDN
# set_property -dict {PACKAGE_PIN U18 IOSTANDARD LVCMOS33} [get_ports {CN4[34]}] # Sheet1!C167:D167; shared with CAM_HS
# set_property -dict {PACKAGE_PIN N17 IOSTANDARD LVCMOS33} [get_ports {CN4[35]}] # Sheet1!A168:B168; shared with CAM_XCLK
# set_property -dict {PACKAGE_PIN P17 IOSTANDARD LVCMOS33} [get_ports {CN4[36]}] # Sheet1!C168:D168; shared with CAM_PCLK
# set_property -dict {PACKAGE_PIN AB18 IOSTANDARD LVCMOS33} [get_ports {CN4[37]}] # Sheet1!A169:B169; shared with CAM_RST
# set_property -dict {PACKAGE_PIN N15 IOSTANDARD LVCMOS33} [get_ports {CN4[38]}] # Sheet1!C169:D169; shared with CAM_VS

# Earlier HDL aliases - alternatives to spreadsheet names, not additional pins

# HDMI 2 / SD SPI example
# set_property -dict {PACKAGE_PIN W19 IOSTANDARD LVCMOS33} [get_ports {sys_clk}]
# set_property -dict {PACKAGE_PIN Y19 IOSTANDARD LVCMOS33} [get_ports {sys_rst_n}]
# set_property -dict {PACKAGE_PIN M13 IOSTANDARD LVCMOS33} [get_ports {sd_clk}]
# set_property -dict {PACKAGE_PIN N13 IOSTANDARD LVCMOS33} [get_ports {sd_cs_n}]
# set_property -dict {PACKAGE_PIN L13 IOSTANDARD LVCMOS33} [get_ports {sd_miso}]
# set_property -dict {PACKAGE_PIN N14 IOSTANDARD LVCMOS33} [get_ports {sd_mosi}]
# set_property -dict {PACKAGE_PIN A13 IOSTANDARD TMDS_33} [get_ports {tmds_clk_p}]
# set_property -dict {PACKAGE_PIN F18 IOSTANDARD TMDS_33} [get_ports {tmds_data_p[2]}]
# set_property -dict {PACKAGE_PIN B15 IOSTANDARD TMDS_33} [get_ports {tmds_data_p[1]}]
# set_property -dict {PACKAGE_PIN E16 IOSTANDARD TMDS_33} [get_ports {tmds_data_p[0]}]
# set_property -dict {PACKAGE_PIN D14 IOSTANDARD LVCMOS33} [get_ports {ddc_scl}]
# set_property -dict {PACKAGE_PIN E14 IOSTANDARD LVCMOS33} [get_ports {ddc_sda}]

# LED vector alternative
# set_property -dict {PACKAGE_PIN N20 IOSTANDARD LVCMOS33} [get_ports {LED[0]}]
# set_property -dict {PACKAGE_PIN M20 IOSTANDARD LVCMOS33} [get_ports {LED[1]}]
# set_property -dict {PACKAGE_PIN N22 IOSTANDARD LVCMOS33} [get_ports {LED[2]}]
# set_property -dict {PACKAGE_PIN M22 IOSTANDARD LVCMOS33} [get_ports {LED[3]}]

# Dual-camera / Ethernet example
# set_property -dict {PACKAGE_PIN C19 IOSTANDARD LVCMOS33} [get_ports {eth_txc}]
# set_property -dict {PACKAGE_PIN A20 IOSTANDARD LVCMOS33} [get_ports {eth_rxd[0]}]
# set_property -dict {PACKAGE_PIN B21 IOSTANDARD LVCMOS33} [get_ports {eth_rxd[1]}]
# set_property -dict {PACKAGE_PIN A21 IOSTANDARD LVCMOS33} [get_ports {eth_rxd[2]}]
# set_property -dict {PACKAGE_PIN E21 IOSTANDARD LVCMOS33} [get_ports {eth_rxd[3]}]
# set_property -dict {PACKAGE_PIN D21 IOSTANDARD LVCMOS33} [get_ports {eth_txd[0]}]
# set_property -dict {PACKAGE_PIN G21 IOSTANDARD LVCMOS33} [get_ports {eth_txd[1]}]
# set_property -dict {PACKAGE_PIN G22 IOSTANDARD LVCMOS33} [get_ports {eth_txd[2]}]
# set_property -dict {PACKAGE_PIN G15 IOSTANDARD LVCMOS33} [get_ports {eth_txd[3]}]
# set_property -dict {PACKAGE_PIN H14 IOSTANDARD LVCMOS33} [get_ports {eth_rst_n}]
# set_property -dict {PACKAGE_PIN B20 IOSTANDARD LVCMOS33} [get_ports {eth_rx_ctl}]
# set_property -dict {PACKAGE_PIN C18 IOSTANDARD LVCMOS33} [get_ports {eth_rxc}]
# set_property -dict {PACKAGE_PIN F20 IOSTANDARD LVCMOS33} [get_ports {eth_tx_ctl}]
# set_property -dict {PACKAGE_PIN L21 IOSTANDARD LVCMOS33} [get_ports {cam1_data[0]}]
# set_property -dict {PACKAGE_PIN M21 IOSTANDARD LVCMOS33} [get_ports {cam1_data[1]}]
# set_property -dict {PACKAGE_PIN L20 IOSTANDARD LVCMOS33} [get_ports {cam1_data[2]}]
# set_property -dict {PACKAGE_PIN L19 IOSTANDARD LVCMOS33} [get_ports {cam1_data[3]}]
# set_property -dict {PACKAGE_PIN L18 IOSTANDARD LVCMOS33} [get_ports {cam1_data[4]}]
# set_property -dict {PACKAGE_PIN M18 IOSTANDARD LVCMOS33} [get_ports {cam1_data[5]}]
# set_property -dict {PACKAGE_PIN N19 IOSTANDARD LVCMOS33} [get_ports {cam1_data[6]}]
# set_property -dict {PACKAGE_PIN N18 IOSTANDARD LVCMOS33} [get_ports {cam1_data[7]}]
# set_property -dict {PACKAGE_PIN L15 IOSTANDARD LVCMOS33} [get_ports {cam1_scl}]
# set_property -dict {PACKAGE_PIN L14 IOSTANDARD LVCMOS33} [get_ports {cam1_sda}]
# set_property -dict {PACKAGE_PIN R17 IOSTANDARD LVCMOS33} [get_ports {cam1_vsync}]
# set_property -dict {PACKAGE_PIN P16 IOSTANDARD LVCMOS33} [get_ports {cam1_href}]
# set_property -dict {PACKAGE_PIN R14 IOSTANDARD LVCMOS33} [get_ports {cam1_pclk}]
# set_property -dict {PACKAGE_PIN T21 IOSTANDARD LVCMOS33} [get_ports {cam2_data[0]}]
# set_property -dict {PACKAGE_PIN T18 IOSTANDARD LVCMOS33} [get_ports {cam2_data[1]}]
# set_property -dict {PACKAGE_PIN R18 IOSTANDARD LVCMOS33} [get_ports {cam2_data[2]}]
# set_property -dict {PACKAGE_PIN Y22 IOSTANDARD LVCMOS33} [get_ports {cam2_data[3]}]
# set_property -dict {PACKAGE_PIN Y21 IOSTANDARD LVCMOS33} [get_ports {cam2_data[4]}]
# set_property -dict {PACKAGE_PIN AB22 IOSTANDARD LVCMOS33} [get_ports {cam2_data[5]}]
# set_property -dict {PACKAGE_PIN AB21 IOSTANDARD LVCMOS33} [get_ports {cam2_data[6]}]
# set_property -dict {PACKAGE_PIN V20 IOSTANDARD LVCMOS33} [get_ports {cam2_data[7]}]
# set_property -dict {PACKAGE_PIN U20 IOSTANDARD LVCMOS33} [get_ports {cam2_scl}]
# set_property -dict {PACKAGE_PIN U18 IOSTANDARD LVCMOS33} [get_ports {cam2_sda}]
# set_property -dict {PACKAGE_PIN U17 IOSTANDARD LVCMOS33} [get_ports {cam2_vsync}]
# set_property -dict {PACKAGE_PIN N15 IOSTANDARD LVCMOS33} [get_ports {cam2_href}]
# set_property -dict {PACKAGE_PIN N17 IOSTANDARD LVCMOS33} [get_ports {cam2_pclk}]
# set_property -dict {PACKAGE_PIN AB18 IOSTANDARD LVCMOS33} [get_ports {cam_pwdn}]
# set_property -dict {PACKAGE_PIN U21 IOSTANDARD LVCMOS33} [get_ports {cam_rst_n}]
# set_property CLOCK_DEDICATED_ROUTE FALSE [get_nets cam1_pclk_IBUF]
# set_property CLOCK_DEDICATED_ROUTE FALSE [get_nets cam2_pclk_IBUF]

# Additional configuration settings supplied with the DDR3 test (optional alternatives)
# set_property BITSTREAM.GENERAL.COMPRESS true [current_design]
# set_property BITSTREAM.CONFIG.SPI_FALL_EDGE Yes [current_design]

# Power and ground connector positions - never get_ports assignments
# CN3 pin 1: 5V
# CN3 pin 2: 5V
# CN3 pin 3: GND
# CN3 pin 4: GND
# CN3 pin 15: GND
# CN3 pin 16: GND
# CN3 pin 27: GND
# CN3 pin 28: GND
# CN3 pin 39: GND
# CN3 pin 40: GND
# CN4 pin 1: 5V
# CN4 pin 2: 5V
# CN4 pin 3: GND
# CN4 pin 4: GND
# CN4 pin 15: GND
# CN4 pin 16: GND
# CN4 pin 27: GND
# CN4 pin 28: GND
# CN4 pin 39: GND
# CN4 pin 40: GND

# Schematic-only functions without a supplied package-pin mapping
# FAN_PWM, dedicated JTAG/programming, XADC VP/VN and raw BTB/MGT connections:
# no FPGA package pins inferred. The supplied PDF is the carrier schematic.
