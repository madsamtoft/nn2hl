namespace eval build {}

proc build::report {stage} {
    set report_dir [file join [file normalize [cfg::require BUILD_DIR]] reports]
    file mkdir $report_dir
    report_utilization -file [file join $report_dir ${stage}_utilization.rpt]
    report_utilization -hierarchical -file [file join $report_dir ${stage}_hierarchy.rpt]
    report_timing_summary -delay_type min_max -report_unconstrained -file [file join $report_dir ${stage}_timing.rpt]
    check_timing -verbose -file [file join $report_dir ${stage}_check_timing.rpt]
}

proc build::synthesize {} {
    set threads [cfg::require THREADS]
    if {![string is integer -strict $threads] || $threads < 1} { error "THREADS must be a positive integer" }
    set_param general.maxThreads $threads
    synth_design -top [cfg::require TOP] -part [cfg::require PART] -mode [cfg::require MODE]
    if {[cfg::require MODE] eq "out_of_context" && [llength [get_ports -quiet [cfg::require CLOCK_PORT]]] != 1} {
        error "CLOCK_PORT must identify one top-level clock port; check FPGA_CLOCK_PORT."
    }
    if {[llength [get_clocks -quiet]] == 0} { error "No clocks are constrained. Add the actual clock constraints before continuing." }
    write_checkpoint -force [file join [file normalize [cfg::require BUILD_DIR]] post_synth.dcp]
    build::report synth
}

proc build::run {} {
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
    puts "Bitstream: $bitstream"
}
