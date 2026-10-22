set script_dir [file dirname [file normalize [info script]]]
set ::repo_root [file normalize [file join $script_dir ../..]]
cd $::repo_root

set exit_code 0
set flow ""
set status_file ""
if {[catch {
    foreach script {common clock_ip project build clock_sim ooc} { source [file join $script_dir ${script}.tcl] }
    cfg::parse {*}$argv
    set status_file [cfg::get NN2HL_STATUS_FILE ""]
    set flow [cfg::require FLOW]
    set inputs [file normalize [cfg::require INPUTS]]
    source [util::require_file $inputs]
    cfg::parse {*}$::project_settings INPUTS=$inputs FLOW=$flow
    cfg::paths
    if {[version -short] ne [cfg::require VERSION]} { error "Expected Vivado [cfg::require VERSION], running [version -short]" }
    # Cap project/IP preparation and open_run/report work as well as run workers.
    set_param general.maxThreads [cfg::threads]
    foreach key {SYNTH_THREADS IMPL_THREADS} { cfg::threads $key }
    if {$flow ni {project synth build clock-sim check gui ooc-synth}} { error "Unsupported FLOW=$flow" }
    if {$flow eq "ooc-synth"} {
        ooc::run
    } else {
        if {$flow in {check gui}} { project::open_existing } else { project::create }
        project::check 0
        switch -- $flow {
        project { puts "Project ready: [project::path]" }
        synth { build::synthesize }
        build { build::run }
        clock-sim { clock_sim::run }
        check { project::check }
        gui {
            project::check
            if {[file isfile [file join [cfg::require BUILD_DIR] build-receipt.txt]]} { open_run impl_1 }
            puts "GUI project: [project::path]"
        }
        }
    }
} message options]} {
    puts stderr "Vivado $flow failed: $message"
    puts stderr [dict get $options -errorinfo]
    if {$flow in {project synth build}} { catch {project::invalidate} }
    set exit_code 1
}
if {$status_file ne ""} {
    if {[catch {
        set fd [open $status_file w]
        puts $fd $exit_code
        close $fd
    } message]} {
        puts stderr "Cannot record Vivado result: $message"
        set exit_code 1
    }
}
if {$flow ne "gui" || $exit_code != 0} {
    catch {close_project}
    exit $exit_code
}
