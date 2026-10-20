# Read-only inspection of a synthesized/routed ShengtengMiniTop checkpoint.
# vivado -mode batch -source vivado/scripts/audit_clocking.tcl \
#   -tclargs <post_synth.dcp|post_route.dcp> <new-report-directory>
if {[llength $argv] != 2} { error "Expected checkpoint and new report directory" }
set checkpoint [file normalize [lindex $argv 0]]
set output [file normalize [lindex $argv 1]]
if {[file exists $output]} { error "Refusing to overwrite audit evidence: $output" }
file mkdir $output
open_checkpoint $checkpoint
report_cdc -details -file [file join $output cdc.rpt]
report_clocks -file [file join $output clocks.rpt]
report_clock_interaction -file [file join $output clock_interaction.rpt]
report_clock_utilization -file [file join $output clock_utilization.rpt]
report_timing_summary -delay_type min_max -report_unconstrained -file [file join $output timing.rpt]
report_pulse_width -file [file join $output pulse_width.rpt]
check_timing -verbose -file [file join $output check_timing.rpt]
report_exceptions -file [file join $output exceptions.rpt]
report_methodology -file [file join $output methodology.rpt]
report_drc -file [file join $output drc.rpt]
report_utilization -file [file join $output utilization.rpt]
report_route_status -file [file join $output route_status.rpt]

set fd [open [file join $output structure.txt] w]
puts $fd "Vivado: [version]"
puts $fd "Checkpoint: $checkpoint"
foreach pattern {*/receiver/rxMeta_reg */receiver/rxSync_reg */modelReset_resetMeta_reg */modelReset_reg} {
    set cells [get_cells -hierarchical -filter "NAME =~ $pattern"]
    if {[llength $cells] != 1} { error "Expected one synchronizer register: $pattern" }
    set cell [lindex $cells 0]
    puts $fd "\nCELL $cell REF=[get_property REF_NAME $cell] ASYNC_REG=[get_property ASYNC_REG $cell] LOC=[get_property LOC $cell] BEL=[get_property BEL $cell]"
    foreach pin [get_pins -of_objects $cell] {
        puts $fd "PIN $pin NET=[get_nets -of_objects $pin]"
        if {[get_property REF_PIN_NAME $pin] eq "Q"} {
            puts $fd "IMMEDIATE_LOADS [get_pins -leaf -of_objects [get_nets -of_objects $pin] -filter {DIRECTION == IN}]"
            puts $fd "SEQUENTIAL_ENDPOINTS [all_fanout -flat -endpoints_only -from $pin]"
        }
    }
}
foreach port {RESET UART1_RX} {
    puts $fd "\nASYNC_PORT $port ENDPOINTS [all_fanout -flat -endpoints_only -from [get_ports $port]]"
}
foreach cell [get_cells -hierarchical -filter {REF_NAME == PLLE2_ADV}] {
    report_property -all -file [file join $output pll_properties.rpt] $cell
    set locked [get_pins -of_objects $cell -filter {REF_PIN_NAME == LOCKED}]
    puts $fd "\nLOCKED $locked ENDPOINTS [all_fanout -flat -endpoints_only -from $locked]"
    puts $fd "RESET_TIMING_ARCS [get_timing_arcs -of_objects $cell -filter {FROM_PIN =~ */RST || TO_PIN =~ */RST}]"
}
close $fd
report_timing -from [get_ports RESET] -delay_type min_max -file [file join $output reset_assertion_timing.rpt]
set reset_meta [get_cells -hierarchical -filter {NAME =~ */modelReset_resetMeta_reg}]
set reset_sync [get_cells -hierarchical -filter {NAME =~ */modelReset_reg}]
report_timing -from [get_pins -of_objects $reset_meta -filter {REF_PIN_NAME == Q}] \
    -to [get_pins -of_objects $reset_sync -filter {REF_PIN_NAME == D}] \
    -delay_type max -file [file join $output reset_release_setup.rpt]
report_timing -from [get_pins -of_objects $reset_sync -filter {REF_PIN_NAME == Q}] \
    -delay_type max -file [file join $output reset_distribution_setup.rpt]
set meta [get_cells -hierarchical -filter {NAME =~ */receiver/rxMeta_reg}]
set sync [get_cells -hierarchical -filter {NAME =~ */receiver/rxSync_reg}]
foreach {delay name} {max setup min hold} {
    report_timing -from [get_pins -of_objects $meta -filter {REF_PIN_NAME == Q}] \
        -to [get_pins -of_objects $sync -filter {REF_PIN_NAME == D}] \
        -delay_type $delay -file [file join $output rx_interstage_${name}.rpt]
}
write_verilog -force -mode funcsim [file join $output netlist.v]
close_design
