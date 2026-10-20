# Standalone core estimate. This never creates a board bitstream or uses pins.
namespace eval ooc {}

proc ooc::run {} {
    if {[cfg::require MODE] ne "ooc"} { error "OOC synthesis requires MODE=ooc" }
    set build_dir [cfg::require BUILD_DIR]
    set rtl_dir [cfg::require RTL_DIR]
    set sources [util::rtl_files $rtl_dir [cfg::require TOP]]
    set init_files [project::parameter_files $sources]
    set period [cfg::require CLOCK_PERIOD_NS]
    if {![string is double -strict $period] || $period <= 0} { error "CLOCK_PERIOD_NS must be positive" }
    set threads [cfg::require THREADS]
    if {![string is integer -strict $threads] || $threads < 1} { error "THREADS must be positive" }
    file mkdir [file join $build_dir reports]
    set clock_xdc [file join $build_dir core_clock.xdc]
    set fd [open $clock_xdc w]
    puts $fd [format {create_clock -name core_clock -period %s [get_ports clock]} $period]
    close $fd

    create_project -in_memory -part [cfg::require PART]
    add_files -fileset sources_1 -norecurse $sources
    set headers [util::find_files $rtl_dir {.vh .svh}]
    if {[llength $headers] > 0} {
        add_files -fileset sources_1 -norecurse $headers
        set_property FILE_TYPE {Verilog Header} [get_files $headers]
    }
    if {[llength $init_files] > 0} {
        add_files -fileset sources_1 -norecurse $init_files
        set_property FILE_TYPE {Memory Initialization Files} [get_files $init_files]
    }
    foreach source $sources {
        if {[string tolower [file extension $source]] eq ".sv"} {
            set_property FILE_TYPE SystemVerilog [get_files $source]
        }
    }
    set_property include_dirs [list $::repo_root $rtl_dir] [get_filesets sources_1]
    add_files -fileset constrs_1 -norecurse $clock_xdc
    set extra [cfg::get CORE_XDC ""]
    if {$extra ne ""} {
        add_files -fileset constrs_1 -norecurse [util::require_file $extra]
    }
    set_property top ModelTop [get_filesets sources_1]
    update_compile_order -fileset sources_1
    set_param general.maxThreads $threads
    synth_design -mode out_of_context -top ModelTop -part [cfg::require PART]
    write_checkpoint -force [file join $build_dir post_synth.dcp]
    report_utilization -file [file join $build_dir reports synth_utilization.rpt]
    report_timing_summary -delay_type min_max -report_unconstrained -file [file join $build_dir reports synth_timing.rpt]
    check_timing -verbose -file [file join $build_dir reports synth_check_timing.rpt]
    puts "OOC synthesis complete: model=[cfg::require MODEL] P=[cfg::require PARALLELISM] part=[cfg::require PART]"
    puts "OOC reports: [file join $build_dir reports]"
}
