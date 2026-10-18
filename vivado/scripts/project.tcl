namespace eval project {}

proc project::parameter_files {rtl_files} {
    set result {}
    foreach rtl $rtl_files {
        set fd [open $rtl r]
        set contents [read $fd]
        close $fd
        foreach {match init_file} [regexp -all -inline {\.INIT_FILE\("([^"]+)"\)} $contents] {
            set path [file normalize [file join $::repo_root $init_file]]
            if {![file isfile $path]} { error "Parameter initialization file missing: $path" }
            lappend result $path
        }
    }
    return [lsort -unique $result]
}

proc project::create {} {
    set build_dir [file normalize [cfg::require BUILD_DIR]]
    set rtl_dir [file normalize [cfg::require RTL_DIR]]
    set mode [cfg::require MODE]
    set rtl_files [util::find_files $rtl_dir {.v .sv .vhd .vhdl}]
    if {[llength $rtl_files] == 0} { error "No generated RTL found in $rtl_dir. Run make compile-model first." }

    set wrappers [util::find_files [cfg::get WRAPPER_DIR ""] {.v .sv .vhd .vhdl}]
    set sources [lsort -unique [concat $rtl_files $wrappers]]
    set headers [lsort -unique [concat [util::find_files $rtl_dir {.vh .svh}] [util::find_files [cfg::get WRAPPER_DIR ""] {.vh .svh}]]]
    set memory_files [lsort -unique [concat [util::find_files $rtl_dir {.hex .mem}] [util::find_files [cfg::get PARAMETER_DIR ""] {.hex .mem}]]]
    # Include exactly the referenced generated partitions, without stale banks
    # from other models or test elaborations in the same generated directory.
    set memory_files [lsort -unique [concat $memory_files [project::parameter_files $rtl_files]]]

    if {$mode eq "default"} {
        set constraints [util::find_files [cfg::require XDC_DIR] {.xdc}]
        if {[llength $constraints] == 0} { error "Board build needs active .xdc files in [cfg::require XDC_DIR] for top [cfg::require TOP]." }
    } else {
        set period [cfg::require CLOCK_PERIOD_NS]
        if {[cfg::bool CLOCKING]} { set period [expr {1000.0 / [clock_ip::frequency CLOCK_INPUT_MHZ]}] }
        if {![string is double -strict $period] || $period <= 0} { error "CLOCK_PERIOD_NS must be positive" }
        set port [cfg::require CLOCK_PORT]
        file mkdir $build_dir
        set clock_xdc [file join $build_dir core_clock.xdc]
        set fd [open $clock_xdc w]
        puts $fd [format {create_clock -name core_clock -period %s [get_ports %s]} [list $period] [list $port]]
        close $fd
        set constraints [list $clock_xdc]
        set core_xdc [cfg::get CORE_XDC ""]
        if {$core_xdc ne ""} {
            if {![file isfile $core_xdc]} { error "CORE_XDC does not exist: $core_xdc" }
            lappend constraints [file normalize $core_xdc]
        }
    }

    create_project -force [cfg::require PROJECT] [file join $build_dir project] -part [cfg::require PART]
    add_files -fileset sources_1 -norecurse $sources
    if {[llength $headers] > 0} {
        add_files -fileset sources_1 -norecurse $headers
        set_property FILE_TYPE {Verilog Header} [get_files $headers]
    }
    if {[llength $memory_files] > 0} {
        add_files -fileset sources_1 -norecurse $memory_files
        set_property FILE_TYPE {Memory Initialization Files} [get_files $memory_files]
    }
    foreach source $sources {
        switch -- [string tolower [file extension $source]] {
            .sv { set_property FILE_TYPE SystemVerilog [get_files $source] }
            .vhd - .vhdl { set_property FILE_TYPE {VHDL 2008} [get_files $source] }
        }
    }
    set include_dirs [list $::repo_root $rtl_dir]
    foreach header $headers { lappend include_dirs [file dirname $header] }
    set_property include_dirs [lsort -unique $include_dirs] [get_filesets sources_1]
    add_files -fileset constrs_1 -norecurse $constraints
    set_property top [cfg::require TOP] [get_filesets sources_1]
    if {[cfg::bool CLOCKING]} { clock_ip::prepare }
    update_compile_order -fileset sources_1
}
