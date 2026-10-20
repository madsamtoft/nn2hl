# Only loaded for the generated-clock board wrapper. UART is asynchronous to the
# internal clock: exclude the pin to the first sampling flop, retain stage 1->2.
# Source after synthesis so hierarchy checks can fail instead of being ignored
# by the restricted XDC command parser. Constraints persist in checkpoints.
# No_buffer leaves IBUF inference and the primary clock with the board top;
# restore the Wizard's configured input jitter (default 0.010 UI), whose IP XDC
# is commented for this input mode. This is an assumption, not a measurement.
set input_period [expr {1000.0 / [clock_ip::frequency CLOCK_INPUT_MHZ]}]
set jitter_ui [get_property CONFIG.PRIM_IN_JITTER [get_ips nn2hl_clock_wizard]]
set_input_jitter [get_clocks -of_objects [get_ports [cfg::require CLOCK_PORT]]] [expr {$input_period * $jitter_ui}]
set rx_meta [get_cells -hierarchical -filter {NAME =~ */receiver/rxMeta_reg}]
set rx_sync [get_cells -hierarchical -filter {NAME =~ */receiver/rxSync_reg}]
set reset_meta [get_cells -hierarchical -filter {NAME =~ */modelReset_resetMeta_reg}]
set reset_sync [get_cells -hierarchical -filter {NAME =~ */modelReset_reg}]
if {[llength $rx_meta] != 1 || [llength $rx_sync] != 1 || [llength $reset_meta] != 1 || [llength $reset_sync] != 1} {
    error "Clocked board expected exactly one UART/reset synchronizer chain"
}
set_property ASYNC_REG TRUE [concat $rx_meta $rx_sync $reset_meta $reset_sync]
set_false_path -from [get_ports UART1_RX] -to [get_pins -of_objects $rx_meta -filter {REF_PIN_NAME == D}]
# Button and LOCKED are asynchronous reset requests. Recovery/removal into the
# two assertion flops is intentional; their release is synchronized by the chain.
set_false_path -to [get_pins -of_objects [concat $reset_meta $reset_sync] -filter {REF_PIN_NAME == PRE}]
# The button also drives clock-IP RST, not a valid recovery/removal endpoint.
# Its asynchronous RST->LOCKED arc leads only to these same two PRE pins.
# Their exceptions cover the reset paths; do not blanket-exclude RESET.
# UART TX has no synchronous receiving clock on this board interface.
set_false_path -to [get_ports UART1_TX]
