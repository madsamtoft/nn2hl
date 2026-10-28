# Clocking Wizard properties inspected with list_property/report_property in
# Vivado 2026.1, xilinx.com:ip:clk_wiz:6.0. Never copy generated IP HDL into RTL.
namespace eval clock_ip { variable script_path [file normalize [info script]] }

proc clock_ip::frequency {key} {
    set value [cfg::require $key]
    if {![string is double -strict $value] || !($value > 0 && $value < 1e6)} {
        error "$key must be a positive finite frequency in MHz"
    }
    return [format %.6f $value]
}

proc clock_ip::prepare {} {
    variable script_path
    set input [clock_ip::frequency CLOCK_INPUT_MHZ]
    set output [clock_ip::frequency CLOCK_OUTPUT_MHZ]
    set primitive [string toupper [cfg::require CLOCK_PRIMITIVE]]
    if {$primitive ni {PLL MMCM}} { error "CLOCK_PRIMITIVE must be PLL or MMCM" }
    set metadata [file join [cfg::require RTL_DIR] clock-output-hz.txt]
    if {![file isfile $metadata]} { error "Missing $metadata; regenerate the board RTL with make compile-model" }
    set fd [open $metadata r]; set rtl_hz [string trim [read $fd]]; close $fd
    if {![string is integer -strict $rtl_hz] || abs($rtl_hz - $output * 1e6) > 0.01} {
        error "RTL UART frequency ($rtl_hz Hz) differs from CLOCK_OUTPUT_MHZ=$output; regenerate RTL"
    }
    set settings [list CONFIG.PRIMITIVE $primitive CONFIG.PRIM_IN_FREQ $input \
        CONFIG.PRIM_SOURCE No_buffer \
        CONFIG.CLKOUT1_USED true CONFIG.CLKOUT1_REQUESTED_OUT_FREQ $output \
        CONFIG.CLKOUT1_REQUESTED_PHASE 0.000 CONFIG.CLKOUT1_REQUESTED_DUTY_CYCLE 50.000 \
        CONFIG.CLKOUT1_DRIVES BUFG CONFIG.USE_RESET true CONFIG.RESET_TYPE ACTIVE_HIGH \
        CONFIG.USE_LOCKED true CONFIG.USE_DYN_RECONFIG false CONFIG.USE_PHASE_ALIGNMENT true \
        CONFIG.PRIMARY_PORT clk_in1 CONFIG.CLK_OUT1_PORT clk_out1 \
        CONFIG.RESET_PORT reset CONFIG.LOCKED_PORT locked]
    for {set n 2} {$n <= 7} {incr n} { lappend settings CONFIG.CLKOUT${n}_USED false }
    set dir [file join [file normalize [cfg::require BUILD_DIR]] clock_ip]
    set xci [file join $dir nn2hl_clock_wizard nn2hl_clock_wizard.xci]
    set stamp [file join $dir configuration.txt]
    set fd [open $script_path r]; set script [read $fd]; close $fd
    set signature [list [version] [cfg::require PART] $settings $script]
    set previous ""
    if {[file isfile $stamp]} { set fd [open $stamp r]; set previous [read $fd]; close $fd }
    if {$previous eq $signature && [file isfile $xci]} {
        puts "Reusing Clocking Wizard configuration: $xci"
        read_ip $xci
    } else {
        file delete -force $dir
        file mkdir $dir
        create_ip -vlnv xilinx.com:ip:clk_wiz:6.0 -module_name nn2hl_clock_wizard -dir $dir
        set ip [get_ips nn2hl_clock_wizard]
        foreach {property value} $settings {
            if {$property ni [list_property $ip]} { error "Clocking Wizard does not support $property in [version -short]" }
        }
        set_property -dict $settings $ip
    }
    set ip [get_ips nn2hl_clock_wizard]
    if {[get_property IS_LOCKED $ip]} { error "Clocking Wizard IP is locked; regenerate with this tool version" }
    # Synthesize the generated implementation with the top-level synthesis run,
    # rather than leaving an unresolved OOC synthesis stub.
    set_property generate_synth_checkpoint false [get_files $xci]
    generate_target all $ip
    report_property -all -file [file join $dir properties.rpt] $ip
    set fd [open $stamp w]; puts -nonewline $fd $signature; close $fd
}

# IS_SEQUENTIAL classifies DSP48E1 by primitive type, even when its used
# datapath has no registers. A tied-off CLK is valid only in that configuration.
# DSP48E1's DREG/ADREG are bypassed when USE_DPORT is false (UG479 and the
# installed Vivado 2026.1 DSP48E1 simulation model's ad_mult selection).
proc clock_ip::unused_clock_pin {cell pin} {
    set ref [get_property REF_NAME $cell]
    if {$ref ni {RAMB18E1 RAMB36E1 DSP48E1}} { return 0 }
    set nets [get_nets -quiet -of_objects $pin]
    set tied_off [expr {[llength $nets] == 1 && [get_property TYPE $nets] in {GROUND POWER}}]
    if {$ref in {RAMB18E1 RAMB36E1}} { return $tied_off }
    if {!$tied_off && [llength $nets] != 0} { return 0 }
    if {[catch {get_property USE_DPORT $cell} dport] || ![string is boolean -strict $dport]} { return 0 }
    set registers {AREG BREG CREG MREG PREG ACASCREG BCASCREG ALUMODEREG INMODEREG OPMODEREG CARRYINREG CARRYINSELREG}
    if {$dport} { lappend registers DREG ADREG }
    foreach property $registers {
        if {[catch {get_property $property $cell} value] ||
            ![string is integer -strict $value] || $value != 0} { return 0 }
    }
    return 1
}

proc clock_ip::verify {} {
    set input_period [expr {1000.0 / [clock_ip::frequency CLOCK_INPUT_MHZ]}]
    set output_period [expr {1000.0 / [clock_ip::frequency CLOCK_OUTPUT_MHZ]}]
    set input_clock [get_clocks -of_objects [get_ports [cfg::require CLOCK_PORT]]]
    if {[llength $input_clock] != 1 || abs([get_property PERIOD $input_clock] - $input_period) > 0.001} {
        error "Physical clock constraint differs from CLOCK_INPUT_MHZ"
    }
    set primitive [string toupper [cfg::require CLOCK_PRIMITIVE]]
    set ref [expr {$primitive eq "PLL" ? "PLLE2_ADV" : "MMCME2_ADV"}]
    set cells [get_cells -hierarchical -filter "REF_NAME == $ref"]
    if {[llength $cells] != 1} { error "Expected one implemented $ref" }
    # Synthesis may flatten wrapper ports. Query the physical primitive instead.
    set output_pin [get_pins -of_objects $cells -filter {REF_PIN_NAME == CLKOUT0}]
    set output_clock [get_clocks -of_objects $output_pin]
    if {[llength $output_clock] != 1 || abs([get_property PERIOD $output_clock] - $output_period) > 0.001} {
        error "Generated clock does not match CLOCK_OUTPUT_MHZ"
    }
    if {![get_property IS_GENERATED $output_clock]} { error "Internal clock must be derived from the clock primitive" }
    if {[llength [get_cells -quiet -hierarchical -filter {IS_BLACKBOX == 1}]] != 0} { error "Unimplemented synthesis blackboxes remain" }
    set clock_pins [get_pins -of_objects [get_cells -hierarchical -filter {IS_SEQUENTIAL == 1}] -filter {IS_CLOCK == 1}]
    set checked 0
    foreach pin $clock_pins {
        # Clock modifying primitives have their own input/feedback clocks.
        set cell [get_cells -of_objects $pin]
        if {[get_property REF_NAME $cell] in {PLLE2_ADV MMCME2_ADV}} { continue }
        # Ignore only unused BRAM ports and proven combinational DSP clocks.
        # Every active register clock must still match the generated domain.
        if {[clock_ip::unused_clock_pin $cell $pin]} { continue }
        set clocks [get_clocks -quiet -of_objects $pin]
        if {[llength $clocks] != 1 || $clocks ne $output_clock} { error "Unexpected sequential clock at $pin: $clocks" }
        incr checked
    }
    if {$checked == 0} { error "No sequential clock pins were verified" }
    puts "CLOCK VERIFIED: input=$input_period ns output=$output_period ns primitive=$ref sequential_clock_pins=$checked"
}

proc clock_ip::check_configuration {} {
    set ip [get_ips -quiet nn2hl_clock_wizard]
    if {[llength $ip] != 1 || [get_property IS_LOCKED $ip]} { error "Missing or locked nn2hl_clock_wizard IP" }
    foreach {key expected} [list CONFIG.PRIMITIVE [cfg::require CLOCK_PRIMITIVE] \
        CONFIG.PRIM_SOURCE No_buffer CONFIG.PRIM_IN_FREQ [clock_ip::frequency CLOCK_INPUT_MHZ] \
        CONFIG.CLKOUT1_REQUESTED_OUT_FREQ [clock_ip::frequency CLOCK_OUTPUT_MHZ] \
        CONFIG.USE_LOCKED true CONFIG.USE_RESET true] {
        set actual [get_property $key $ip]
        if {[string is double -strict $expected] && [string is double -strict $actual]} {
            if {abs($actual - $expected) < 0.001} { continue }
        } elseif {[string equal -nocase $actual $expected]} { continue }
        error "Clock IP property $key differs: expected=$expected actual=$actual"
    }
}
