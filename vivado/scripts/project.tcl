namespace eval project {}

proc project::path {} {
    return [file join [cfg::require BUILD_DIR] project "[cfg::require PROJECT].xpr"]
}

proc project::invalidate {} {
    foreach name [list build-receipt.txt "[cfg::require PROJECT].bit" post_synth.dcp post_place.dcp post_route.dcp] {
        file delete -force [file join [cfg::require BUILD_DIR] $name]
    }
}

proc project::open_existing {} {
    open_project [util::require_file [project::path]]
    set state [file join [cfg::require BUILD_DIR] project-state.tcl]
    util::require_file $state
    set requested $::project_signature
    source $state
    if {$::project_signature ne $requested} {
        error "Project inputs changed: [project::path]. Run make fpga-project or fpga-build for this configuration."
    }
    if {[get_property PART [current_project]] ne [cfg::require PART]} { error "Project FPGA part differs from requested PART" }
    if {[get_property TOP [get_filesets sources_1]] ne [cfg::require TOP]} { error "Project sources_1 top differs from requested TOP" }
}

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
    set xpr [project::path]
    set state [file join [cfg::require BUILD_DIR] project-state.tcl]
    if {[file isfile $xpr] && [file isfile $state]} {
        set requested $::project_signature
        source $state
        set previous $::project_signature
        source [cfg::require INPUTS]
        if {$previous eq $requested} {
            project::open_existing
            puts "Reusing project: $xpr"
            return
        }
    }
    project::invalidate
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
    # Apply the existing post-synthesis constraints through the project so that
    # open_run and implementation see the same clocks, properties and exceptions.
    set loader [file join $build_dir async-constraints.tcl]
    set fd [open $loader w]
    # Unmanaged evaluation does not reliably set info script to this filename.
    puts $fd [list uplevel #0 [list source [file join $build_dir project-state.tcl]]]
    puts $fd {uplevel #0 [list source [file join $::repo_root vivado scripts run_hook.tcl]]}
    puts $fd {::run_hook::constraints}
    close $fd
    add_files -fileset constrs_1 -norecurse $loader
    set async [get_files $loader]
    # This production script uses ordinary Tcl (if/concat), outside the XDC
    # parser's supported command subset. Keep it an unmanaged Tcl constraint.
    set_property FILE_TYPE Tcl $async
    set_property USED_IN_SYNTHESIS false $async
    set_property USED_IN_IMPLEMENTATION true $async
    set_property PROCESSING_ORDER LATE $async
    set_property top [cfg::require TOP] [get_filesets sources_1]
    if {[cfg::bool CLOCKING]} { clock_ip::prepare }
    add_files -fileset sim_1 -norecurse [file join $::repo_root vivado sim clock_board_tb.sv]
    set_property top clock_board_tb [get_filesets sim_1]
    set_property generic [list INPUT_MHZ=[clock_ip::frequency CLOCK_INPUT_MHZ] \
        OUTPUT_MHZ=[clock_ip::frequency CLOCK_OUTPUT_MHZ]] [get_filesets sim_1]
    # The same persistent project owns synthesis, implementation and GUI results.
    file copy -force [cfg::require INPUTS] $state
    set hooks [file join $build_dir hooks]
    file mkdir $hooks
    foreach {name action} {synth-pre synth_pre impl-pre impl_pre route-post route_post} {
        set path [file join $hooks ${name}.tcl]
        set fd [open $path w]
        puts $fd [list uplevel #0 [list source $state]]
        puts $fd {uplevel #0 [list source [file join $::repo_root vivado scripts run_hook.tcl]]}
        puts $fd "::run_hook::$action"
        close $fd
    }
    set_property STEPS.SYNTH_DESIGN.TCL.PRE [file join $hooks synth-pre.tcl] [get_runs synth_1]
    set_property STEPS.PHYS_OPT_DESIGN.IS_ENABLED [cfg::bool PHYS_OPT 1] [get_runs impl_1]
    set_property STEPS.OPT_DESIGN.TCL.PRE [file join $hooks impl-pre.tcl] [get_runs impl_1]
    set_property STEPS.ROUTE_DESIGN.TCL.POST [file join $hooks route-post.tcl] [get_runs impl_1]
    add_files -fileset utils_1 -norecurse [concat [list $state [cfg::require ASYNC_IO_TCL]] [glob [file join $hooks *.tcl]]]
    update_compile_order -fileset sources_1
    puts "Project: $xpr"
}

proc project::check {{results 1}} {
    foreach path $::project_files { util::require_file [file join $::repo_root $path] }
    set actual {}
    foreach file [get_files -all] {
        set path [get_property NAME $file]
        util::require_file $path
        lappend actual [file normalize $path]
    }
    foreach path [concat [util::find_files [cfg::require RTL_DIR] {.v .sv .vhd .vhdl .vh .svh}] \
                         [project::parameter_files [util::find_files [cfg::require RTL_DIR] {.v .sv}]] \
                         [util::find_files [cfg::require XDC_DIR] {.xdc}] [list [cfg::require ASYNC_IO_TCL]]] {
        if {[file normalize $path] ni $actual} { error "Required source is not registered in [project::path]: $path" }
    }
    clock_ip::check_configuration
    foreach relative $::project_files {
        if {[file extension $relative] in {.v .sv .vhd .vhdl .vh .svh .hex .mem .xdc} &&
            [file normalize [file join $::repo_root $relative]] ni $actual} {
            error "Required project file is not registered: $relative"
        }
    }
    update_compile_order -fileset sources_1
    set synth_status [get_property STATUS [get_runs synth_1]]
    set impl_status [get_property STATUS [get_runs impl_1]]
    puts "PROJECT CHECK: [project::path] model=[cfg::require MODEL] P=[cfg::require PARALLELISM] synth=$synth_status impl=$impl_status"
    set receipt [file join [cfg::require BUILD_DIR] build-receipt.txt]
    if {$results && [file isfile $receipt]} {
        set fd [open $receipt r]
        set recorded [dict create]
        foreach line [split [string trim [read $fd]] \n] {
            set separator [string first = $line]
            if {$separator < 1} { error "Malformed build receipt: $receipt" }
            set key [string range $line 0 [expr {$separator - 1}]]
            if {[dict exists $recorded $key]} { error "Duplicate receipt key $key in $receipt" }
            dict set recorded $key [string range $line [expr {$separator + 1}] end]
        }
        close $fd
        foreach {key value} [list top [cfg::require TOP] sources_top [cfg::require TOP] \
            part [cfg::require PART] model [cfg::require MODEL] parallelism [cfg::require PARALLELISM] \
            profile [cfg::require PROFILE] verification_id [cfg::get VERIFICATION_ID ""] \
            project_signature $::project_signature rtl_identity_sha256 $::project_rtl_identity_sha256 \
            timing PASS implementation PASS synthesized_hierarchy PASS] {
            if {![dict exists $recorded $key] || [dict get $recorded $key] ne $value} {
                error "Build receipt identity mismatch: $key expected=$value in $receipt"
            }
        }
        set expected_project [string range [project::path] [expr {[string length $::repo_root] + 1}] end]
        if {[dict get $recorded project] ne $expected_project} { error "Receipt belongs to a different .xpr: $receipt" }
        foreach run {synth_1 impl_1} {
            if {[get_property NEEDS_REFRESH [get_runs $run]] || [get_property PROGRESS [get_runs $run]] ne "100%"} {
                error "Completed receipt has stale/incomplete $run: [project::path]"
            }
            open_run $run
            build::verify_identity
            clock_ip::verify
            build::verify_constraints
            set stage [expr {$run eq "synth_1" ? "check_synth" : "check_route"}]
            build::report $stage
            if {$run eq "impl_1"} { build::accept_timing }
            close_design
        }
        foreach name [list post_synth.dcp post_route.dcp "[cfg::require PROJECT].bit"] {
            util::require_file [file join [cfg::require BUILD_DIR] $name]
        }
        puts "PROJECT CHECK PASS: completed synthesis, routed implementation and timing accessible through open_run"
    } else {
        puts "PROJECT CHECK PASS: sources/constraints/IP validated; no accepted completed build asserted"
    }
}
