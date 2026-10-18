namespace eval cfg { variable values; array set values {} }
namespace eval util {}

proc cfg::parse {args} {
    variable values
    array unset values
    foreach arg $args {
        set separator [string first "=" $arg]
        if {$separator < 1} { error "Expected KEY=VALUE, got '$arg'" }
        set values([string range $arg 0 [expr {$separator - 1}]]) [string range $arg [expr {$separator + 1}] end]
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

proc cfg::paths {} {
    variable values
    foreach key {BUILD_ROOT BUILD_DIR RTL_DIR PARAMETER_DIR WRAPPER_DIR XDC_DIR ASYNC_IO_TCL} {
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
