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

proc build::verify_constraints {} {
    foreach pattern {*/receiver/rxMeta_reg */receiver/rxSync_reg */modelReset_resetMeta_reg */modelReset_reg} {
        set cells [get_cells -quiet -hierarchical -filter "NAME =~ $pattern"]
        if {[llength $cells] != 1 || ![get_property ASYNC_REG $cells]} {
            error "Production asynchronous constraints are missing at $pattern"
        }
    }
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

proc build::launch {run {step ""}} {
    set_param general.maxThreads [cfg::threads]
    set object [get_runs $run]
    if {[get_property NEEDS_REFRESH $object]} { reset_run $run }
    set status [get_property STATUS $object]
    if {[get_property PROGRESS $object] eq "100%" &&
        [string match *Complete* $status] && ($step eq "" || [string match "$step Complete*" $status])} {
        puts "Reusing completed run: $run ($status)"
        return
    }
    if {[string match *ERROR* $status] || [string match *Failed* $status]} { reset_run $run }
    set args [list $run -jobs 1]
    if {$step ne ""} { lappend args -to_step $step }
    launch_runs {*}$args
    wait_on_run $run
    if {[get_property PROGRESS $object] ne "100%" || ![string match *Complete* [get_property STATUS $object]]} {
        error "Vivado run $run failed: [get_property STATUS $object]; inspect [get_property DIRECTORY $object]/runme.log"
    }
}

proc build::synthesize {} {
    build::launch synth_1
    open_run synth_1
    build::verify_identity
    clock_ip::verify
    build::verify_constraints
    write_checkpoint -force [file join [cfg::require BUILD_DIR] post_synth.dcp]
    build::report synth
    close_design
}

proc build::accept_timing {} {
    set timing_failed 0
    foreach delay_type {max min} {
        if {[llength [get_timing_paths -quiet -delay_type $delay_type -max_paths 1 -slack_lesser_than 0]] > 0} {
            set timing_failed 1
        }
    }
    if {$timing_failed && [cfg::bool FAIL_TIMING 1]} { error "Timing failed. See reports/route_timing.rpt." }
    return $timing_failed
}

proc build::run {} {
    variable sources_top
    variable synthesized_hierarchy
    if {[cfg::require MODE] ne "default"} { error "A board bitstream requires MODE=default" }
    set build_dir [file normalize [cfg::require BUILD_DIR]]
    set bitstream [file join $build_dir "[cfg::require PROJECT].bit"]
    build::launch synth_1
    # Keep the supervisor free of netlist/timing/report allocations while the
    # implementation worker runs. close_design need not return that heap to the
    # OS. Implementation reads the project's synthesis DCP, not post_synth.dcp.
    set code [catch {build::launch impl_1 write_bitstream} message options]
    # Also export synthesis diagnostics when implementation fails. This reuses
    # synth_1; it does not synthesize again or alter implementation inputs.
    build::synthesize
    if {$code} { return -options $options $message }
    open_run impl_1
    build::verify_identity
    clock_ip::verify
    build::verify_constraints
    set timing_failed [build::accept_timing]
    set run_dir [get_property DIRECTORY [get_runs impl_1]]
    file copy -force [util::require_file [file join $run_dir "[cfg::require TOP].bit"]] $bitstream
    # Receipt is written only after successful bitstream generation. Python
    # binds this actual implementation to the RTL/model hashes and bitstream.
    set fd [open [file join $build_dir build-receipt.txt] w]
    foreach {key value} [list top [cfg::require TOP] design_name [get_property NAME [current_design]] \
        sources_top $sources_top synthesized_hierarchy $synthesized_hierarchy \
        project [string range [project::path] [expr {[string length $::repo_root] + 1}] end] \
        project_signature $::project_signature rtl_identity_sha256 $::project_rtl_identity_sha256 bitstream_file [file tail $bitstream] \
        part [get_property PART [current_project]] profile [cfg::require PROFILE] \
        model [cfg::require MODEL] parallelism [cfg::require PARALLELISM] pipelining [cfg::get PIPELINING 0] \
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
