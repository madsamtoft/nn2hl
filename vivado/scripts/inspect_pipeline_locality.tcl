# Read-only routed-checkpoint census. Run in an isolated working directory:
# vivado -mode batch -source <this file> -tclargs <checkpoint> <new report dir>
# No project/run is opened and no design, checkpoint or constraint is written.
if {$argc != 2} {
    error "Usage: inspect_pipeline_locality.tcl <checkpoint.dcp> <new-report-directory>"
}
set checkpoint [file normalize [lindex $argv 0]]
set output [file normalize [lindex $argv 1]]
if {![file isfile $checkpoint]} { error "Missing checkpoint: $checkpoint" }
if {[file exists $output]} { error "Refusing to overwrite evidence: $output" }
file mkdir $output

proc pin_location {pin} {
    set cell [get_cells -quiet -of_objects [get_pins -quiet $pin]]
    if {[llength $cell] == 0} { return "unavailable" }
    return [get_property LOC $cell]
}

# Attribute each endpoint to its worst failing path, not every possible fanin.
# Keep 'other' explicit: the first ten paths do not describe the whole design.
proc path_family {source destination} {
    if {[string match */modelReset_reg/* $source]} { return model_reset }
    if {[regexp {/(stageActive|stageRunning)_[^/]*reg[^/]*/} $source]} { return stage_control }
    if {[regexp {/fabric/requests_.*address_} $source]} {
        if {[regexp {/fabric/mask_.*_reg/D$} $destination]} { return request_to_mask }
        if {[string match */fabric/readPortEligible_* $destination]} { return request_to_eligibility }
        if {[regexp {/fabric/(needed|arrived|results|readInitialized)_} $destination]} {
            return request_to_initialization
        }
    }
    if {[regexp {/fabric/mask_.*_reg/R$} $destination]} { return mask_admission_reset }
    if {[regexp {/fabric/(mask|readPortEligible)_} $source] &&
        [regexp {/fabric/(mask|address|valid)_} $destination]} { return candidate_feedback }
    if {[string match */windows/replayEntry_reg/* $source]} {
        if {[regexp {/(bias|weight)_[0-9]+/} $destination]} { return conv_replay_parameter }
        return conv_replay_operand_or_control
    }
    if {[regexp {/fabric/(needed|arrived|results|readInitialized)_} $destination]} {
        return other_initialization_or_assembly
    }
    return other
}

open_checkpoint $checkpoint
set identity [open [file join $output inspection.txt] w]
puts $identity "tool=[version -short]"
puts $identity "checkpoint=$checkpoint"
puts $identity "part=[get_property PART [current_design]]"
puts $identity "classification=one worst failing max-delay path per endpoint pin"
close $identity
report_timing_summary -file [file join $output timing-summary.rpt]
report_route_status -file [file join $output route-status.rpt]
report_high_fanout_nets -max_nets 100 -timing -load_types \
    -file [file join $output high-fanout.rpt]

set limit 1000000
set paths [get_timing_paths -delay_type max -slack_lesser_than 0 -nworst 1 -max_paths $limit]
if {[llength $paths] >= $limit} { error "Census truncated at $limit paths" }
set endpoints [dict create]
foreach path $paths endpoint [get_property ENDPOINT_PIN $paths] slack [get_property SLACK $paths] {
    if {![dict exists $endpoints $endpoint] ||
        $slack < [get_property SLACK [dict get $endpoints $endpoint]]} {
        dict set endpoints $endpoint $path
    }
}
set table [open [file join $output failing-endpoints.tsv] w]
puts $table "family\tslack_ns\tdata_delay_ns\tlogic_levels\tstartpoint\tendpoint\tsource_LOC\tdestination_LOC"
set counts [dict create]
set representatives [dict create]
dict for {endpoint path} $endpoints {
    set source [get_property STARTPOINT_PIN $path]
    set family [path_family $source $endpoint]
    dict incr counts $family
    set rows [expr {[dict exists $representatives $family] ? [dict get $representatives $family] : {}}]
    # get_timing_paths is slack ordered; retain a bounded detailed sample.
    if {[llength $rows] < 20} { dict lappend representatives $family $path }
    puts $table [join [list $family [get_property SLACK $path] \
        [get_property DATAPATH_DELAY $path] [get_property LOGIC_LEVELS $path] \
        $source $endpoint [pin_location $source] [pin_location $endpoint]] "\t"]
}
close $table
set count_file [open [file join $output family-counts.tsv] w]
puts $count_file "family\tworst_path_attributed_endpoint_pins"
foreach family [lsort [dict keys $counts]] {
    puts $count_file "$family\t[dict get $counts $family]"
    set sample [dict get $representatives $family]
    report_timing -of_objects $sample \
        -path_type full_clock_expanded -input_pins \
        -file [file join $output "$family.rpt"]
}
puts $count_file "TOTAL\t[dict size $endpoints]"
close $count_file

# Include noncritical initialization paths; absence in the failing census does
# not establish the slack of the V10 boundary. These reports overlap the census.
foreach stem {requests needed readInitialized classified readPortEligible prepared} {
    set cells [get_cells -quiet -hierarchical -filter "NAME =~ */fabric/${stem}_*reg*"]
    if {[llength $cells]} {
        report_timing -to $cells -delay_type max -max_paths 20 -nworst 1 \
            -path_type full_clock_expanded -input_pins \
            -file [file join $output "target-$stem.rpt"]
    }
}
puts "Census complete: [dict size $endpoints] failing endpoint pins."
puts "Reconcile TOTAL with timing-summary.rpt before quoting complete coverage."
close_design
