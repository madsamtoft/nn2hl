namespace eval cfg { variable values; array set values {} }
namespace eval util {}

proc cfg::parse {args} {
    variable values
    array unset values
    set index 0
    while {$index < [llength $args]} {
        set arg [lindex $args $index]
        set separator [string first "=" $arg]
        if {$separator >= 0} {
            set key [string range $arg 0 [expr {$separator - 1}]]
            set value [string range $arg [expr {$separator + 1}] end]
        } else {
            set key $arg
            incr index
            if {$index >= [llength $args]} { error "Missing value for configuration variable: $key" }
            set value [lindex $args $index]
            if {[regexp {^[A-Z][A-Z0-9_]*=} $value]} {
                error "Missing value for configuration variable: $key (next argument is '$value')"
            }
        }
        if {![regexp {^[A-Z][A-Z0-9_]*$} $key]} { error "Invalid configuration key: '$key'" }
        if {[info exists values($key)]} { error "Duplicate configuration key: $key" }
        set values($key) $value
        incr index
    }
}

proc cfg::get {name default} {
    variable values
    if {[info exists values($name)]} { return $values($name) }
    return $default
}

proc cfg::require {name} {
    set value [cfg::get $name ""]
    if {[string trim $value] eq ""} { error "Missing configuration variable: $name" }
    return $value
}

proc cfg::bool {name {default 0}} {
    set value [cfg::get $name $default]
    if {![string is boolean -strict $value]} { error "$name must be boolean, got '$value'" }
    return [expr {$value ? 1 : 0}]
}

proc cfg::threads {{name THREADS}} {
    set threads [cfg::get $name [cfg::require THREADS]]
    if {![string is integer -strict $threads] || $threads < 1 || $threads > 8} {
        error "$name must be an integer from 1 to 8, got '$threads'"
    }
    return $threads
}

proc cfg::paths {} {
    variable values
    foreach key {BUILD_ROOT BUILD_DIR RTL_DIR PARAMETER_DIR WRAPPER_DIR XDC_DIR ASYNC_IO_TCL CORE_XDC} {
        if {[info exists values($key)] && $values($key) ne ""} {
            set values($key) [file normalize [file join $::repo_root $values($key)]]
        }
    }
}

proc util::require_file {path} {
    if {![file isfile $path] || ![file readable $path] || [file size $path] == 0} {
        error "Missing, unreadable or empty file: $path"
    }
    return $path
}

proc util::find_files {directory extensions} {
    set result {}
    if {$directory eq "" || ![file isdirectory $directory]} { return $result }
    foreach item [glob -nocomplain -directory $directory *] {
        if {[file isdirectory $item]} {
            set result [concat $result [util::find_files $item $extensions]]
        } elseif {[string tolower [file extension $item]] in $extensions} {
            lappend result [file normalize $item]
        }
    }
    return [lsort -unique $result]
}

proc util::rtl_files {directory top} {
    set main [file normalize [file join $directory ${top}.sv]]
    util::require_file $main
    set result {}
    foreach path [util::find_files $directory {.v .sv .vhd .vhdl}] {
        if {[file tail $path] in {ShengtengMiniTop.sv FPGATop.sv ModelTop.sv} && $path ne $main} {
            continue
        }
        lappend result $path
    }
    return $result
}
