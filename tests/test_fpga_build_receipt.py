"""Run the production Tcl flow with tool stubs; never launch Vivado or JTAG."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]

HARNESS = r'''
set ::repo_root [lindex $argv 0]
set build_dir [lindex $argv 1]
set configured_top [lindex $argv 2]
set ::sources_top [lindex $argv 3]
set ::actual_top [lindex $argv 4]
set ::missing_module [lindex $argv 5]
set ::fail_implementation [lindex $argv 6]
set ::opened_runs {}
source [file join $::repo_root vivado scripts common.tcl]
source [file join $::repo_root vivado scripts build.tcl]
source [file join $::repo_root vivado scripts project.tcl]
namespace eval clock_ip {}
proc clock_ip::verify {} {}
set ::project_signature fixture-signature
set ::project_rtl_identity_sha256 fixture-rtl-hash
cfg::parse TOP=$configured_top PART=xc7a200tfbv484-2 PROFILE=shengteng_mini \
    MODEL=mnist_int8 PARALLELISM=4 PROJECT=nn_mnist_int8 BUILD_DIR=$build_dir \
    MODE=default THREADS=1 CLOCKING=0 CLOCK_INPUT_MHZ=50 CLOCK_OUTPUT_MHZ=100 \
    CLOCK_PRIMITIVE=PLL VERIFICATION_ID=fixture \
    XDC_DIR=[file join $::repo_root vivado constraints] \
    ASYNC_IO_TCL=[file join $::repo_root vivado clocking async_io.tcl]

proc set_param {args} {}
proc get_filesets {name} { return $name }
proc get_runs {name} { return $name }
proc open_run {name} { lappend ::opened_runs $name }
proc close_design {} {}
proc current_design {} { return design_object }
proc current_project {} { return project_object }
proc get_property {property object} {
    switch -- $property {
        NAME { return design_1 }
        TOP { return $::sources_top }
        PART { return xc7a200tfbv484-2 }
        NEEDS_REFRESH {
            if {$object eq "impl_1" && [llength $::opened_runs]} {
                error "Supervisor opened a netlist before implementation finished"
            }
            if {$object eq "impl_1" && $::fail_implementation eq "fail"} {
                error "Implementation worker failed"
            }
            return 0
        }
        PROGRESS { return 100% }
        STATUS { return {write_bitstream Complete!} }
        DIRECTORY { return $::build_dir }
        ASYNC_REG { return 1 }
        default { error "Unexpected property: $property" }
    }
}
proc get_cells {args} {
    set filter [lindex $args end]
    if {[string first {NAME =~ } $filter] == 0} { return synchronizer }
    if {[string first "REF_NAME == FPGATop " $filter] >= 0} { set module FPGATop } \
    elseif {[string first "REF_NAME == ModelTop " $filter] >= 0} { set module ModelTop } \
    else { error "Unexpected hierarchy query: $args" }
    if {$::missing_module eq $module} { return {} }
    if {$module eq "FPGATop" && $::actual_top ne "ShengtengMiniTop"} { return {} }
    return [list cell_$module]
}
proc write_checkpoint {args} { puts "CHECKPOINT [file tail [lindex $args end]]" }
proc build::report {stage} {}
proc get_timing_paths {args} { return {} }
set fd [open [file join $build_dir ShengtengMiniTop.bit] w]
puts $fd {stub bitstream}
close $fd
if {[catch {build::run} message]} {
    puts stderr $message
    exit 1
}
if {$::opened_runs ne {synth_1 impl_1}} { error "Incorrect project runs opened" }
'''


class BuildReceiptTest(unittest.TestCase):
    def test_post_route_optimization_is_opt_in_and_preserves_the_timing_gate(self):
        harness = r'''
set ::repo_root [lindex $argv 0]
set mode [lindex $argv 1]
set ::project_settings [list BUILD_DIR=/unused]
if {$mode ne "default"} { lappend ::project_settings POST_ROUTE_PHYS_OPT=$mode }
source [file join $::repo_root vivado scripts run_hook.tcl]
set ::events {}
proc build::verify_identity {} { lappend ::events identity }
proc build::verify_constraints {} { lappend ::events constraints }
proc phys_opt_design {args} {
    if {$args ne {-routing_opt -critical_pin_opt -restruct_opt}} { error "Unexpected optimization options" }
    lappend ::events optimize
}
proc build::report {stage} { lappend ::events report }
proc report_drc {args} { lappend ::events drc }
proc build::accept_timing {} {
    lappend ::events timing
    if {[lindex $::argv 2] eq "fail"} { error "Timing failed" }
}
proc write_checkpoint {args} { lappend ::events checkpoint }
set failed [catch {run_hook::route_post} message]
puts [list $failed $::events $message]
'''
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory) / 'route-hook.tcl'
            script.write_text(harness)
            for mode, gate, expected in [
                ('default', 'pass', '0 {identity constraints report drc timing checkpoint}'),
                ('0', 'pass', '0 {identity constraints report drc timing checkpoint}'),
                ('1', 'pass', '0 {identity constraints optimize report drc timing checkpoint}'),
                ('1', 'fail', '1 {identity constraints optimize report drc timing}'),
                ('invalid', 'pass', '1 {identity constraints}'),
            ]:
                with self.subTest(mode=mode, gate=gate):
                    result = subprocess.run(['tclsh', str(script), str(ROOT), mode, gate],
                                            capture_output=True, text=True, timeout=5)
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertTrue(result.stdout.startswith(expected), result.stdout)

    def test_runs_reuse_completed_results_reset_stale_runs_and_propagate_failure(self):
        harness = r'''
source [lindex $argv 0]
source [lindex $argv 1]
set mode [lindex $argv 2]
cfg::parse THREADS=6
proc set_param {args} {}
proc get_runs {name} { return $name }
proc get_property {key object} {
    switch -- $key {
        NEEDS_REFRESH { return [expr {$::mode eq "stale"}] }
        STATUS { return [expr {$::mode in {cached stale} ? "write_bitstream Complete!" : "Not started"}] }
        PROGRESS { return [expr {$::mode in {cached stale} ? "100%" : "0%"}] }
        DIRECTORY { return /run/diagnostics }
    }
}
proc reset_run {name} { puts RESET; set ::mode fresh }
proc launch_runs {args} { puts LAUNCH }
proc wait_on_run {name} { if {$::mode ne "failure"} { set ::mode cached } }
if {[catch {build::launch impl_1 write_bitstream} message]} { puts stderr $message; exit 1 }
'''
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory) / 'runs.tcl'
            script.write_text(harness)
            for mode in ('cached', 'stale', 'fresh', 'failure'):
                with self.subTest(mode=mode):
                    result = subprocess.run(['tclsh', str(script), str(ROOT / 'vivado/scripts/common.tcl'),
                        str(ROOT / 'vivado/scripts/build.tcl'), mode], capture_output=True, text=True, timeout=5)
                    self.assertEqual(result.returncode, 1 if mode == 'failure' else 0)
                    self.assertEqual('LAUNCH' in result.stdout, mode != 'cached')
                    self.assertEqual('RESET' in result.stdout, mode == 'stale')
                    if mode == 'failure':
                        self.assertIn('/run/diagnostics/runme.log', result.stderr)

    def run_tcl(self, configured='ShengtengMiniTop', sources='ShengtengMiniTop',
                actual='ShengtengMiniTop', missing='none', implementation='pass'):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            harness = base / 'receipt.tcl'
            harness.write_text(HARNESS)
            result = subprocess.run([shutil.which('tclsh') or 'tclsh', str(harness), str(ROOT), str(base),
                                     configured, sources, actual, missing, implementation],
                                    capture_output=True, text=True, timeout=10)
            receipt_path = base / 'build-receipt.txt'
            receipt = (dict(line.split('=', 1) for line in receipt_path.read_text().splitlines())
                       if receipt_path.exists() else None)
            return result, receipt

    def test_internal_design_name_is_separate_from_configured_rtl_top(self):
        result, receipt = self.run_tcl()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(receipt['top'], 'ShengtengMiniTop')
        self.assertEqual(receipt['design_name'], 'design_1')
        self.assertEqual(receipt['sources_top'], 'ShengtengMiniTop')
        self.assertEqual(receipt['synthesized_hierarchy'], 'PASS')
        self.assertEqual(receipt['model'], 'mnist_int8')
        self.assertEqual(receipt['parallelism'], '4')
        self.assertEqual(receipt['implementation'], 'PASS')
        self.assertEqual(receipt['timing'], 'PASS')

    def test_wrong_synthesis_configuration_or_hierarchy_never_writes_receipt(self):
        for settings, message in (({'configured': 'FPGATop', 'sources': 'FPGATop'}, 'Mini requires'),
                                  ({'sources': 'FPGATop'}, 'Sources top'),
                                  ({'actual': 'FPGATop'}, 'synthesized FPGATop'),
                                  ({'missing': 'ModelTop'}, 'synthesized ModelTop')):
            with self.subTest(settings=settings):
                result, receipt = self.run_tcl(**settings)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(message, result.stderr)
                self.assertIsNone(receipt)

    def test_implementation_failure_preserves_synthesis_diagnostics_without_acceptance(self):
        result, receipt = self.run_tcl(implementation='fail')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Implementation worker failed', result.stderr)
        self.assertIn('CHECKPOINT post_synth.dcp', result.stdout)
        self.assertIsNone(receipt)


if __name__ == '__main__':
    unittest.main()
