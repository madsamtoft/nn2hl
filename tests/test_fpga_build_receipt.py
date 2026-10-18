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
source [file join $::repo_root vivado scripts common.tcl]
source [file join $::repo_root vivado scripts build.tcl]
cfg::parse TOP=$configured_top PART=xc7a200tfbv484-2 PROFILE=shengteng_mini \
    MODEL=mnist_int8 PARALLELISM=4 PROJECT=nn_mnist_int8 BUILD_DIR=$build_dir \
    MODE=default THREADS=1 CLOCKING=0 CLOCK_INPUT_MHZ=50 CLOCK_OUTPUT_MHZ=100 \
    CLOCK_PRIMITIVE=PLL VERIFICATION_ID=fixture \
    XDC_DIR=[file join $::repo_root vivado constraints] \
    ASYNC_IO_TCL=[file join $::repo_root vivado clocking async_io.tcl]

proc set_param {args} {}
proc synth_design {args} {
    set ::requested_synth_top [lindex $args [expr {[lsearch -exact $args -top] + 1}]]
}
proc get_filesets {name} { return $name }
proc current_design {} { return design_object }
proc current_project {} { return project_object }
proc get_property {property object} {
    switch -- $property {
        NAME { return design_1 }
        TOP { return $::sources_top }
        PART { return xc7a200tfbv484-2 }
        default { error "Unexpected property: $property" }
    }
}
proc get_cells {args} {
    set filter [lindex $args end]
    if {[string first "REF_NAME == FPGATop " $filter] >= 0} { set module FPGATop } \
    elseif {[string first "REF_NAME == ModelTop " $filter] >= 0} { set module ModelTop } \
    else { error "Unexpected hierarchy query: $args" }
    if {$::missing_module eq $module} { return {} }
    if {$module eq "FPGATop" && $::actual_top ne "ShengtengMiniTop"} { return {} }
    return [list cell_$module]
}
proc get_clocks {args} { return core_clock }
proc write_checkpoint {args} {}
proc build::report {stage} {}
proc opt_design {} {}
proc place_design {} {}
proc phys_opt_design {} {}
proc route_design {} {}
proc report_drc {args} {}
proc get_timing_paths {args} { return {} }
proc write_bitstream {args} {
    set fd [open [lindex $args end] w]
    puts $fd "stub bitstream"
    close $fd
}
if {[catch {build::run} message]} {
    puts stderr $message
    exit 1
}
if {$::requested_synth_top ne $configured_top} { error "Incorrect synth_design -top argument" }
'''


class BuildReceiptTest(unittest.TestCase):
    def run_tcl(self, configured='ShengtengMiniTop', sources='ShengtengMiniTop',
                actual='ShengtengMiniTop', missing='none'):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            harness = base / 'receipt.tcl'
            harness.write_text(HARNESS)
            result = subprocess.run([shutil.which('tclsh') or 'tclsh', str(harness), str(ROOT), str(base),
                                     configured, sources, actual, missing],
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


if __name__ == '__main__':
    unittest.main()
