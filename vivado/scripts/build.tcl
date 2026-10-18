namespace eval build { variable sources_top; variable synthesized_hierarchy }

proc build::verify_identity {} {
    variable sources_top
    variable synthesized_hierarchy
    set sources_top [get_property TOP [get_filesets sources_1]]
    if {$sources_top ne [cfg::require TOP]} {
        error "Sources top '$sources_top' differs from configured RTL top '[cfg::require TOP]'"
    }
    if {[cfg::require PROFILE] eq "shengteng_mini"} {
        if {[cfg::require TOP] ne "ShengtengMiniTop"} { error "Mini requires TOP=ShengtengMiniTop" }
        # Query the synthesized netlist independently of configuration and the
        # internal design-object NAME (which Vivado may call design_1).
        foreach module {FPGATop ModelTop} {
            set cells [get_cells -quiet -hierarchical -filter "REF_NAME == $module || ORIG_REF_NAME == $module"]
            if {[llength $cells] != 1} { error "Expected one synthesized $module instance; found [llength $cells]" }
        }
    }
    set synthesized_hierarchy PASS
}

proc build::report {stage} {
    set report_dir [file join [file normalize [cfg::require BUILD_DIR]] reports]
    file mkdir $report_dir
    report_utilization -file [file join $report_dir ${stage}_utilization.rpt]
    report_utilization -hierarchical -file [file join $report_dir ${stage}_hierarchy.rpt]
    report_timing_summary -delay_type min_max -report_unconstrained -file [file join $report_dir ${stage}_timing.rpt]
    check_timing -verbose -file [file join $report_dir ${stage}_check_timing.rpt]
    if {[cfg::bool CLOCKING]} {
        report_clocks -file [file join $report_dir ${stage}_clocks.rpt]
        report_clock_networks -file [file join $report_dir ${stage}_clock_networks.rpt]
        report_clock_interaction -file [file join $report_dir ${stage}_clock_interaction.rpt]
        report_clock_utilization -file [file join $report_dir ${stage}_clock_utilization.rpt]
        report_exceptions -file [file join $report_dir ${stage}_exceptions.rpt]
        report_cdc -details -file [file join $report_dir ${stage}_cdc.rpt]
        report_methodology -file [file join $report_dir ${stage}_methodology.rpt]
        clock_ip::verify
    }
}

proc build::synthesize {} {
    set threads [cfg::require THREADS]
    if {![string is integer -strict $threads] || $threads < 1} { error "THREADS must be a positive integer" }
    set_param general.maxThreads $threads
    synth_design -top [cfg::require TOP] -part [cfg::require PART] -mode [cfg::require MODE]
    build::verify_identity
    if {[cfg::bool CLOCKING]} {
        source [file normalize [cfg::get ASYNC_IO_TCL [file join $::repo_root vivado clocking async_io.tcl]]]
    }
    if {[cfg::require MODE] eq "out_of_context" && [llength [get_ports -quiet [cfg::require CLOCK_PORT]]] != 1} {
        error "CLOCK_PORT must identify one top-level clock port; check FPGA_CLOCK_PORT."
    }
    if {[llength [get_clocks -quiet]] == 0} { error "No clocks are constrained. Add the actual clock constraints before continuing." }
    write_checkpoint -force [file join [file normalize [cfg::require BUILD_DIR]] post_synth.dcp]
    build::report synth
}

proc build::run {} {
    variable sources_top
    variable synthesized_hierarchy
    if {[cfg::require MODE] ne "default"} { error "A board bitstream requires MODE=default" }
    set build_dir [file normalize [cfg::require BUILD_DIR]]
    set bitstream [file join $build_dir "[cfg::require PROJECT].bit"]
    # A failed rebuild must not leave a stale bitstream at this output path.
    file delete -force $bitstream
    build::synthesize
    opt_design
    place_design
    if {[cfg::bool PHYS_OPT 1]} { phys_opt_design }
    write_checkpoint -force [file join $build_dir post_place.dcp]
    route_design
    write_checkpoint -force [file join $build_dir post_route.dcp]
    build::report route
    report_drc -file [file join $build_dir reports route_drc.rpt]

    set timing_failed 0
    foreach delay_type {max min} {
        set paths [get_timing_paths -quiet -delay_type $delay_type -max_paths 1 -slack_lesser_than 0]
        if {[llength $paths] > 0} {
            puts "WARNING: Negative $delay_type delay slack: [get_property SLACK [lindex $paths 0]] ns"
            set timing_failed 1
        }
    }
    if {$timing_failed && [cfg::bool FAIL_TIMING 1]} { error "Timing failed. See reports/route_timing.rpt." }
    # Standard DRCs, including missing pins and I/O standards, remain enabled.
    write_bitstream -force $bitstream
    # Receipt is written only after successful bitstream generation. Python
    # binds this actual implementation to the RTL/model hashes and bitstream.
    set fd [open [file join $build_dir build-receipt.txt] w]
    foreach {key value} [list top [cfg::require TOP] design_name [get_property NAME [current_design]] \
        sources_top $sources_top synthesized_hierarchy $synthesized_hierarchy \
        part [get_property PART [current_project]] profile [cfg::require PROFILE] \
        model [cfg::require MODEL] parallelism [cfg::require PARALLELISM] \
        verification_id [cfg::get VERIFICATION_ID ""] \
        clock_input_mhz [cfg::require CLOCK_INPUT_MHZ] clock_output_mhz [cfg::require CLOCK_OUTPUT_MHZ] \
        primitive [cfg::require CLOCK_PRIMITIVE] \
        xdc [join [lmap path [util::find_files [cfg::require XDC_DIR] {.xdc}] {string range $path [expr {[string length $::repo_root] + 1}] end}] {;}] \
        async_io_tcl [string range [file normalize [cfg::require ASYNC_IO_TCL]] [expr {[string length $::repo_root] + 1}] end] \
        timing [expr {$timing_failed ? "FAIL" : "PASS"}] implementation PASS] {
        puts $fd "$key=$value"
    }
    close $fd
    puts "Bitstream: $bitstream"
}
