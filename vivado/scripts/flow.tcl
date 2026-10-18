set script_dir [file dirname [file normalize [info script]]]
set ::repo_root [file normalize [file join $script_dir ../..]]
cd $::repo_root

set exit_code 0
if {[catch {
    source [file join $script_dir common.tcl]
    source [file join $script_dir clock_ip.tcl]
    source [file join $script_dir project.tcl]
    source [file join $script_dir build.tcl]
    source [file join $script_dir clock_sim.tcl]
    cfg::parse {*}$argv
    set flow [cfg::require FLOW]
    set mode [cfg::require MODE]
    if {$flow ni {project synth build clock-sim}} { error "FLOW must be project, synth, build or clock-sim" }
    if {$mode ni {out_of_context default}} { error "MODE must be out_of_context or default" }
    # Configuration/IP validation can fail during project creation. Invalidate
    # the old image before that stage as well, so programming cannot reuse it.
    if {$flow eq "build"} {
        file delete -force [file join [file normalize [cfg::require BUILD_DIR]] build-receipt.txt]
        file delete -force [file join [file normalize [cfg::require BUILD_DIR]] "[cfg::require PROJECT].bit"]
    }
    project::create
    switch -- $flow {
        project { puts "Project created in [cfg::require BUILD_DIR]/project" }
        synth { build::synthesize }
        build { build::run }
        clock-sim { clock_sim::run }
    }
} message options]} {
    puts stderr "Vivado flow failed: $message"
    puts stderr [dict get $options -errorinfo]
    set exit_code 1
}
catch {close_project}
exit $exit_code
