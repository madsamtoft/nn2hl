namespace eval clock_sim {}

proc clock_sim::run {} {
    if {![cfg::bool CLOCKING]} { error "clock-sim requires CLOCKING=1" }
    if {[cfg::require TOP] ne "ShengtengMiniTop"} { error "clock-sim requires ShengtengMiniTop" }
    set bench clock_board_tb
    set build_dir [file normalize [cfg::require BUILD_DIR]]
    set passed [file join $build_dir clock_sim.pass]
    set marker [file join $build_dir project "[cfg::require PROJECT].sim" sim_1 behav xsim clock_sim.pass]
    file delete -force $passed
    file delete -force $marker
    # ParameterMemory's INIT_FILE paths are relative to the repository root;
    # XSim executes inside its own run directory. Preserve that relative layout.
    foreach path [project::parameter_files [util::find_files [cfg::require RTL_DIR] {.v .sv}]] {
        set relative [string range $path [expr {[string length $::repo_root] + 1}] end]
        set destination [file join [file dirname $marker] $relative]
        file mkdir [file dirname $destination]
        file copy -force $path $destination
    }
    add_files -fileset sim_1 -norecurse [file join $::repo_root vivado sim ${bench}.sv]
    set_property top $bench [get_filesets sim_1]
    set_property generic [list INPUT_MHZ=[clock_ip::frequency CLOCK_INPUT_MHZ] \
        OUTPUT_MHZ=[clock_ip::frequency CLOCK_OUTPUT_MHZ]] [get_filesets sim_1]
    set_property xsim.simulate.runtime 0ns [get_filesets sim_1]
    # XSim may also emit compiler metadata relative to Vivado's working directory.
    cd $build_dir
    launch_simulation -simset sim_1 -mode behavioral
    ::run all
    # The testbench writes a success marker only after every assertion passed.
    if {![file isfile $marker]} { error "Clock simulation did not pass; inspect xsim/simulate.log" }
    file copy -force $marker $passed
    close_sim
    cd $::repo_root
    puts "Clock simulation passed: $passed"
}
