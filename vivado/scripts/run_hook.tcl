# Invoked by project-owned hooks using the accepted project-state.tcl.
foreach script {common clock_ip build} {
    uplevel #0 [list source [file join $::repo_root vivado scripts ${script}.tcl]]
}
cfg::parse {*}$::project_settings
cfg::paths
namespace eval run_hook {}

proc run_hook::constraints {} {
    # Implementation subprocesses may hold only the synthesized netlist. Load
    # the existing IP metadata for the production script's jitter query.
    if {[llength [get_ips -quiet nn2hl_clock_wizard]] == 0} {
        read_ip [file join [cfg::require BUILD_DIR] clock_ip nn2hl_clock_wizard nn2hl_clock_wizard.xci]
    }
    source [cfg::require ASYNC_IO_TCL]
}

proc run_hook::impl_pre {} {
    set_param general.maxThreads [cfg::require THREADS]
}

proc run_hook::synth_pre {} {
    set_param general.maxThreads [cfg::require THREADS]
    # Run subprocesses have a different working directory. Supply the literal
    # repository-relative INIT_FILE layout without modifying generated RTL.
    foreach relative $::project_files {
        if {[file extension $relative] ni {.hex .mem}} { continue }
        if {[file pathtype $relative] ne "relative" || ".." in [file split $relative]} {
            error "Initialization path must be repository-relative: $relative"
        }
        set destination [file join [pwd] $relative]
        file mkdir [file dirname $destination]
        file copy -force [file join $::repo_root $relative] $destination
    }
}

proc run_hook::route_post {} {
    build::verify_identity
    build::verify_constraints
    build::report route
    report_drc -file [file join [cfg::require BUILD_DIR] reports route_drc.rpt]
    build::accept_timing
    write_checkpoint -force [file join [cfg::require BUILD_DIR] post_route.dcp]
}
