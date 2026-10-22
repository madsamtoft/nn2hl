# Invoked by project-owned hooks using the accepted project-state.tcl.
foreach script {common clock_ip build project} {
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
    set_param general.maxThreads [cfg::threads IMPL_THREADS]
}

proc run_hook::synth_pre {} {
    set_param general.maxThreads [cfg::threads SYNTH_THREADS]
    # Run subprocesses have a different working directory. Supply the literal
    # repository-relative INIT_FILE layout without modifying generated RTL.
    set rtl [util::rtl_files [cfg::require RTL_DIR] [cfg::require TOP]]
    foreach path [project::parameter_files $rtl] {
        if {![string match "${::repo_root}/*" $path]} { error "Initialization file is outside repository: $path" }
        set relative [string range $path [expr {[string length $::repo_root] + 1}] end]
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
