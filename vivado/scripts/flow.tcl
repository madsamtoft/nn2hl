set script_dir [file dirname [file normalize [info script]]]
set ::repo_root [file normalize [file join $script_dir ../..]]
cd $::repo_root

set exit_code 0
if {[catch {
    source [file join $script_dir common.tcl]
    source [file join $script_dir project.tcl]
    source [file join $script_dir build.tcl]
    cfg::parse {*}$argv
    set flow [cfg::require FLOW]
    set mode [cfg::require MODE]
    if {$flow ni {project synth build}} { error "FLOW must be project, synth or build" }
    if {$mode ni {out_of_context default}} { error "MODE must be out_of_context or default" }
    project::create
    switch -- $flow {
        project { puts "Project created in [cfg::require BUILD_DIR]/project" }
        synth { build::synthesize }
        build { build::run }
    }
} message options]} {
    puts stderr "Vivado flow failed: $message"
    puts stderr [dict get $options -errorinfo]
    set exit_code 1
}
catch {close_project}
exit $exit_code
