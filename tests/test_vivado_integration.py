"""Vivado orchestration tests with temporary projects and tool stubs, no FPGA."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

from scripts import fpga_identity as identity
from verification import test_reference_provenance as fixtures

ROOT = Path(__file__).resolve().parents[1]

@unittest.skipUnless(shutil.which('tclsh'), 'tclsh is required')
class TclArgumentParsingTest(unittest.TestCase):
    def test_equals_and_split_forms_preserve_values_and_reject_missing_values(self):
        script = r'''
source [lindex $argv 0]
cfg::parse FLOW=project CORE_XDC {constraint file.xdc} PART xc7a200tfbv484-2 NOTE=a=b
if {[cfg::require FLOW] ne "project" || [cfg::require CORE_XDC] ne "constraint file.xdc" ||
    [cfg::require PART] ne "xc7a200tfbv484-2" || [cfg::require NOTE] ne "a=b"} {
    error {Configuration values changed}
}
foreach bad {{FLOW} {FLOW PROJECT=nn} {=value} {FLOW=one FLOW=two} {FLOW project CORE_XDC}} {
    if {![catch {cfg::parse {*}$bad}]} { error "Accepted malformed arguments: $bad" }
}
cfg::parse FLOW project
if {[cfg::get CORE_XDC ""] ne ""} { error {Absent CORE_XDC is not optional} }
cfg::parse THREADS=6 SYNTH_THREADS=1 IMPL_THREADS=4
if {[cfg::threads] != 6 || [cfg::threads SYNTH_THREADS] != 1 || [cfg::threads IMPL_THREADS] != 4} {
    error {Per-stage thread limits changed}
}
cfg::parse THREADS=2
if {[cfg::threads SYNTH_THREADS] != 2 || [cfg::threads IMPL_THREADS] != 2} {
    error {Stage limits must fall back to THREADS}
}
foreach key {THREADS SYNTH_THREADS IMPL_THREADS} {
    foreach bad {0 -1 9 1.5 auto {}} {
        set settings [list THREADS=6]
        if {$key eq "THREADS"} { set settings {} }
        cfg::parse {*}$settings $key=$bad
        if {![catch {cfg::threads $key}]} { error "Accepted $key=$bad" }
    }
}
'''
        with tempfile.TemporaryDirectory() as temp:
            harness = Path(temp) / 'arguments.tcl'
            harness.write_text(script)
            result = subprocess.run(['tclsh', str(harness), str(ROOT / 'vivado/scripts/common.tcl')],
                                    text=True, capture_output=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


class ProjectIdentityTest(unittest.TestCase):
    def setUp(self):
        fixture = fixtures.ReferenceProvenanceTest()
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        self.fixture = fixture
        self.root = fixture.root
        old = Path.cwd()
        os.chdir(self.root)
        self.addCleanup(os.chdir, old)
        shutil.copytree(ROOT / 'vivado', 'vivado', ignore=shutil.ignore_patterns('build', 'messages', 'local.mk'))
        subprocess.run(['git', 'init', '-q'], check=True, capture_output=True)
        subprocess.run(['git', 'add', 'vivado'], check=True, capture_output=True)
        self.rtl = Path('generated/fpga/fixture_int8/p4')
        self.rtl.mkdir(parents=True)
        self.init = Path('generated/parameters/partition.hex')
        self.init.parent.mkdir(parents=True)
        self.init.write_text('01\n')
        (self.rtl / 'ShengtengMiniTop.sv').write_text('module ShengtengMiniTop; M #(.INIT_FILE("generated/parameters/partition.hex")) m(); endmodule')
        (self.rtl / 'clock-output-hz.txt').write_text('100000000\n')
        (self.rtl / 'input-config.json').write_text(json.dumps({'mode': 'quantized'}))
        data = dict(identity.model_identity('fixture_int8'), model='fixture_int8', parallelism=4,
                    top='ShengtengMiniTop', profile='shengteng_mini', clock_input_mhz=50, clock_output_mhz=100,
                    primitive='PLL', baud=5000000, input_configuration={'mode': 'quantized'}, precision=fixture.precision, rtl_sha256=identity.rtl_hashes(self.rtl))
        (self.rtl / 'identity.json').write_text(json.dumps(data))
        self.settings = dict(BUILD_ROOT='vivado/build/fixture_int8/p4', BUILD_DIR='vivado/build/fixture_int8/p4/board',
            MODEL='fixture_int8', PARALLELISM='4', TOP='ShengtengMiniTop', PROFILE='shengteng_mini',
            CLOCK_INPUT_MHZ='50', CLOCK_OUTPUT_MHZ='100', CLOCK_PRIMITIVE='PLL', BAUD='5000000',
            REQUANTIZE='32', SOFTMAX='24', RTL_DIR=str(self.rtl), WRAPPER_DIR='vivado/rtl',
            XDC_DIR='vivado/constraints', ASYNC_IO_TCL='vivado/clocking/async_io.tcl', PARAMETER_DIR='artifacts/fixture_int8')
        self.dest = Path(self.settings['BUILD_DIR']) / 'requested-inputs.tcl'

    def inputs(self, **overrides):
        identity.project_inputs(self.dest, self.settings | overrides)
        return re.search(r'set ::project_signature "([a-f0-9]+)"', self.dest.read_text())[1]

    def test_content_changes_invalidate_without_relying_on_mtimes(self):
        first = self.inputs()
        self.assertEqual(first, self.inputs())
        for path in (self.init, Path('vivado/constraints/artix7_200t_mini.xdc'), Path('vivado/scripts/build.tcl')):
            original = path.read_bytes()
            stat = path.stat()
            path.write_bytes(original + b'\n')
            os.utime(path, ns=(stat.st_atime_ns, stat.st_mtime_ns))
            self.assertNotEqual(first, self.inputs(), str(path))
            path.write_bytes(original)
        self.assertEqual(first, self.inputs())

    def test_unreferenced_parameter_file_does_not_change_project_identity(self):
        first = self.inputs()
        stale = Path('generated/parameters/unrelated.hex')
        stale.write_text('ff\n')
        self.assertEqual(first, self.inputs())

    def test_stale_standalone_top_is_excluded_from_active_board_sources(self):
        first = self.inputs()
        (self.rtl / 'FPGATop.sv').write_text('module FPGATop; M #(.INIT_FILE("missing.hex")) m(); endmodule')
        self.assertEqual(first, self.inputs())
        self.assertNotIn('FPGATop.sv', identity.rtl_hashes(self.rtl))
        harness = self.root / 'rtl-files.tcl'
        harness.write_text('source [lindex $argv 0]; puts [util::rtl_files [lindex $argv 1] ShengtengMiniTop]')
        result = subprocess.run(['tclsh', str(harness), str(ROOT / 'vivado/scripts/common.tcl'),
                                 str(self.rtl.resolve())], text=True, capture_output=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn('FPGATop.sv', result.stdout)

    def test_missing_rtl_and_initialization_and_wrong_identity_fail_with_paths(self):
        for path in (self.rtl / 'ShengtengMiniTop.sv', self.init, self.fixture.weight):
            data = path.read_bytes()
            path.unlink()
            with self.subTest(path=path), self.assertRaises((ValueError, FileNotFoundError)) as error:
                self.inputs()
            self.assertTrue(str(error.exception))
            path.write_bytes(data)
        for settings in ({'MODEL': 'other_int8'}, {'PARALLELISM': '2'}, {'TOP': 'FPGATop'}, {'BAUD': '57600'}, {'INPUT_MODE': 'raw-uint8'}):
            with self.subTest(settings=settings), self.assertRaises((ValueError, FileNotFoundError)):
                self.inputs(**settings)

    def test_absolute_native_paths_are_serialized_relative_for_docker_reopening(self):
        first = self.inputs()
        self.assertEqual(first, self.inputs(RTL_DIR=str(self.rtl.resolve()), BUILD_DIR=str(self.dest.parent.resolve())))
        self.assertNotIn(str(self.root), self.dest.read_text())

    def test_cleanup_only_removes_selected_marked_outputs(self):
        self.inputs()
        sibling = Path('vivado/build/fixture_int8/p2')
        sibling.mkdir()
        (sibling / 'keep').write_text('other configuration')
        identity.project_inputs(Path('unused'), {'BUILD_ROOT': self.settings['BUILD_ROOT'], 'CLEAN': '1'})
        self.assertFalse(self.dest.parent.exists())
        self.assertTrue((sibling / 'keep').exists())
        self.assertTrue(self.fixture.metadata.exists())
        self.assertTrue(self.fixture.manifest_path.exists())
        for path in ('vivado', 'vivado/scripts', 'artifacts', '.', str(sibling)):
            with self.subTest(path=path), self.assertRaises(ValueError):
                identity.project_inputs(Path('unused'), {'BUILD_ROOT': path, 'CLEAN': '1'})

    def test_receipt_hashes_reject_changed_bitstream_or_checkpoint(self):
        board = Path('build/receipt')
        board.mkdir(parents=True)
        receipt = board / 'build-receipt.txt'
        receipt.write_text('model=fixture_int8\nbitstream_file=selected.bit\n')
        files = [board / name for name in ('selected.bit', 'post_synth.dcp', 'post_route.dcp')]
        for path in files:
            path.write_bytes(b'accepted output')
        identity.receipt_hashes(board)
        identity.receipt_hashes(board, check=True)
        with self.assertRaisesRegex(ValueError, 'selection mismatch'):
            identity.receipt_hashes(board, check=True, expected={'MODEL': 'other_int8'})
        with self.assertRaisesRegex(ValueError, 'selection mismatch'):
            identity.receipt_hashes(board, check=True, expected={'BITSTREAM_FILE': 'wrong.bit'})
        for path in files:
            original = path.read_bytes()
            path.write_bytes(b'changed output')
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, 'hash mismatch'):
                identity.receipt_hashes(board, check=True)
            path.write_bytes(original)

    def test_program_receipt_binds_selected_input_mode_and_rtl_identity(self):
        board = Path('build/program-receipt'); board.mkdir(parents=True)
        receipt = board / 'build-receipt.txt'
        receipt.write_text('model=fixture_int8\nbitstream_file=selected.bit\nrtl_identity_sha256=' +
                           identity.sha256(self.rtl / 'identity.json') + '\n')
        for name in ('selected.bit', 'post_synth.dcp', 'post_route.dcp'):
            (board / name).write_bytes(b'accepted output')
        identity.receipt_hashes(board)
        command = [sys.executable, '-B', '-m', 'scripts.fpga_identity', '--receipt', str(board),
                   '--verify-receipt', '--model', 'fixture_int8', '--rtl-dir', str(self.rtl)]
        env = os.environ | {'PYTHONPATH': str(ROOT)}
        result = subprocess.run(command, env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotEqual(subprocess.run(command + ['--input-mode', 'raw-uint8'],
                                          env=env, capture_output=True).returncode, 0)
        config = self.rtl / 'input-config.json'
        original = config.read_text(); config.write_text('{"mode":"raw-uint8"}')
        self.assertNotEqual(subprocess.run(command, env=env, capture_output=True).returncode, 0)
        config.write_text(original)
        receipt.write_text(receipt.read_text().replace(identity.sha256(self.rtl / 'identity.json'), '0' * 64))
        self.assertNotEqual(subprocess.run(command, env=env, capture_output=True).returncode, 0)

    def test_rtl_reuse_detects_source_parameter_and_clock_changes(self):
        source = Path('src/main/example.scala')
        source.parent.mkdir(parents=True)
        source.write_text('production source fixture')
        Path('build.sbt').write_text('build fixture')
        Path('project').mkdir()
        Path('project/build.properties').write_text('sbt.version=1.12.15')
        command = [sys.executable, '-B', '-m', 'scripts.fpga_identity', '--model', 'fixture_int8',
                   '--parallelism', '4', '--rtl-dir', str(self.rtl), '--baud', '5000000',
                   '--requantize', '32', '--softmax', '24']
        env = os.environ | {'PYTHONPATH': str(ROOT)}
        result = subprocess.run(command, env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(subprocess.run(command + ['--check'], env=env, capture_output=True).returncode, 0)

        # The same emitted bytes must not be reused for a different layout.
        dual_command = command + ['--dualport', 'true']
        self.assertNotEqual(subprocess.run(dual_command + ['--check'], env=env, capture_output=True).returncode, 0)
        result = subprocess.run(dual_command, env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(subprocess.run(dual_command + ['--check'], env=env, capture_output=True).returncode, 0)
        self.assertNotEqual(subprocess.run(command + ['--check'], env=env, capture_output=True).returncode, 0)
        result = subprocess.run(command, env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)

        for path in (source, self.init, self.fixture.weight, self.rtl / 'clock-output-hz.txt', self.rtl / 'input-config.json'):
            original = path.read_bytes()
            path.write_bytes(original + b'changed')
            with self.subTest(path=path):
                self.assertNotEqual(subprocess.run(command + ['--check'], env=env, capture_output=True).returncode, 0)
            path.write_bytes(original)
        self.assertEqual(subprocess.run(command + ['--check'], env=env, capture_output=True).returncode, 0)

    def test_constraints_are_registered_as_late_unmanaged_tcl_not_restricted_xdc(self):
        Path('generated/parameters/unrelated.hex').write_text('ff\n')
        self.inputs(MODE='default', PROJECT='nn_fixture_int8', PART='xc7a200tfbv484-2',
                    CLOCKING='0', PHYS_OPT='1', CLOCK_PORT='FPGA_CLK', THREADS='6',
                    SYNTH_THREADS='1', IMPL_THREADS='4')
        script = self.root / 'create.tcl'
        script.write_text(r'''
source [lindex $argv 0]
source [lindex $argv 1]
source [lindex $argv 2]
set inputs [file normalize [lindex $argv 3]]
source $inputs
cfg::parse {*}$::project_settings INPUTS=$inputs
cfg::paths
proc create_project {args} {}
proc add_files {args} { puts [linsert $args 0 REGISTER] }
proc get_files {args} { return [lindex $args end] }
proc get_filesets {name} { return $name }
proc get_runs {name} { return $name }
proc set_property {args} { puts $args }
proc update_compile_order {args} {}
if {[catch {project::create} message]} { puts stderr $message; exit 1 }
proc get_ips {args} { return clock_ip }
proc get_property {args} { return 0.010 }
proc get_clocks {args} { return sys_clk }
proc get_ports {args} { return FPGA_CLK }
proc get_cells {args} { return synchronizer }
proc get_pins {args} { return pin }
proc set_input_jitter {args} {}
proc set_false_path {args} {}
namespace eval caller {
    proc load {path} { source $path }
}
# Vivado can evaluate a constraint loader inside the open_run caller's scope.
if {[catch {caller::load [file join [cfg::require BUILD_DIR] async-constraints.tcl]} message]} {
    puts stderr $message; exit 1
}
if {[namespace exists ::caller::build] || [namespace exists ::caller::cfg]} { error {Nested helper namespace created} }
if {[llength [info commands ::build::verify_identity]] != 1} { error {Global build helper missing} }
proc set_param {args} { puts "PARAM $args" }
set work [file join [cfg::require BUILD_DIR] synthesis-work]
file mkdir $work
cd $work
if {[catch {::run_hook::synth_pre} message]} { puts stderr $message; exit 1 }
if {![file isfile [file join $work generated parameters partition.hex]]} { error {Referenced parameter not copied} }
if {[file exists [file join $work generated parameters unrelated.hex]]} { error {Stale parameter copied} }
::run_hook::impl_pre
''')
        result = subprocess.run(['tclsh', str(script), str(ROOT / 'vivado/scripts/common.tcl'),
            str(ROOT / 'vivado/scripts/clock_ip.tcl'), str(ROOT / 'vivado/scripts/project.tcl'), str(self.dest)],
            capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        loader = self.dest.parent.resolve() / 'async-constraints.tcl'
        self.assertIn(f'FILE_TYPE Tcl {loader}', result.stdout)
        self.assertIn(f'USED_IN_SYNTHESIS false {loader}', result.stdout)
        self.assertIn(f'USED_IN_IMPLEMENTATION true {loader}', result.stdout)
        self.assertIn(f'PROCESSING_ORDER LATE {loader}', result.stdout)
        self.assertIn(f'REGISTER -fileset constrs_1 -norecurse {loader}', result.stdout)
        self.assertIn('run_hook::constraints', loader.read_text())
        self.assertIn('PARAM general.maxThreads 1', result.stdout)
        self.assertIn('PARAM general.maxThreads 4', result.stdout)
        self.assertIn(f'STEPS.INIT_DESIGN.TCL.PRE {self.dest.parent.resolve() / "hooks/impl-pre.tcl"} impl_1',
                      result.stdout)

class ProjectOpenTest(unittest.TestCase):
    def test_actual_open_project_is_required_and_project_identity_is_checked(self):
        harness_text = r'''
source [lindex $argv 0]
source [lindex $argv 1]
set base [lindex $argv 2]
set mode [lindex $argv 3]
cfg::parse BUILD_DIR=$base PROJECT=selected PART=xc7a200tfbv484-2 TOP=ShengtengMiniTop
set ::project_signature expected
proc open_project {path} {
    puts "OPENED $path"
    if {$::mode eq "broken"} { error "Cannot open corrupt project: $path" }
}
proc current_project {} { return project }
proc get_filesets {args} { return sources_1 }
proc get_property {property object} {
    if {$property eq "PART"} { return [expr {$::mode eq "part" ? "wrong-part" : "xc7a200tfbv484-2"}] }
    return [expr {$::mode eq "top" ? "FPGATop" : "ShengtengMiniTop"}]
}
if {[catch {project::open_existing} message]} { puts stderr $message; exit 1 }
'''
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            (base / 'project').mkdir()
            xpr = base / 'project/selected.xpr'
            state = base / 'project-state.tcl'
            harness = base / 'check.tcl'
            harness.write_text(harness_text)
            for mode in ('valid', 'missing', 'broken', 'part', 'top', 'identity'):
                with self.subTest(mode=mode):
                    xpr.write_text('project fixture')
                    if mode == 'missing':
                        xpr.unlink()
                    state.write_text('set ::project_signature ' + ('wrong' if mode == 'identity' else 'expected'))
                    result = subprocess.run(['tclsh', str(harness), str(ROOT / 'vivado/scripts/common.tcl'),
                        str(ROOT / 'vivado/scripts/project.tcl'), str(base), mode], capture_output=True, text=True, timeout=5)
                    self.assertEqual(result.returncode, 0 if mode == 'valid' else 1, result.stdout + result.stderr)
                    if mode != 'missing':
                        self.assertIn('OPENED ' + str(xpr), result.stdout)
                    if mode != 'valid':
                        self.assertTrue(result.stderr.strip())

class DockerWrapperTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='vivado paths ')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        wrapper = self.root / 'vivado/docker/vivado-docker'
        wrapper.parent.mkdir(parents=True)
        shutil.copy2(ROOT / 'vivado/docker/vivado-docker', wrapper)
        self.wrapper = wrapper
        self.log = self.root / 'docker.jsonl'
        docker = self.root / 'docker'
        docker.write_text('''#!/usr/bin/env python3
import json, os, sys
with open(os.environ['DOCKER_STUB_LOG'], 'a') as stream:
    stream.write(json.dumps(sys.argv[1:]) + '\\n')
if sys.argv[1] == os.environ.get('DOCKER_FAIL_STAGE'):
    print('simulated Docker/Vivado failure', file=sys.stderr)
    sys.exit(int(os.environ.get('DOCKER_FAIL_CODE', '17')))
''')
        docker.chmod(0o755)
        license_file = self.root / 'license file.lic'
        license_file.write_text('existing license fixture')
        self.env = os.environ | {'PATH': str(self.root) + os.pathsep + os.environ['PATH'],
            'DOCKER_STUB_LOG': str(self.log), 'FPGA_LICENSE_FILE': str(license_file)}

    def run_wrapper(self, *args, **env):
        return subprocess.run(['bash', str(self.wrapper), *args], cwd=tempfile.gettempdir(), env=self.env | env,
                              capture_output=True, text=True, timeout=5)


    def test_container_mount_workdir_and_native_absolute_arguments_map_consistently(self):
        result = self.run_wrapper('-mode', 'batch', '-source', str(self.root / 'vivado/scripts/flow.tcl'),
                                  'INPUTS=' + str(self.root / 'build/input.tcl'))
        self.assertEqual(result.returncode, 0, result.stderr)
        records = [json.loads(line) for line in self.log.read_text().splitlines()]
        command = records[-1]
        self.assertEqual(command[0], 'run')
        self.assertIn(str(self.root) + ':/workspace', command)
        self.assertEqual(command[command.index('-w') + 1], '/workspace')
        self.assertIn('/workspace/vivado/scripts/flow.tcl', command)
        self.assertIn('INPUTS=/workspace/build/input.tcl', command)

    def test_docker_preflight_and_vivado_failure_have_distinct_errors(self):
        for stage in ('info', 'image', 'volume', 'run'):
            with self.subTest(stage=stage):
                result = self.run_wrapper('-mode', 'batch', DOCKER_FAIL_STAGE=stage, DOCKER_FAIL_CODE='19')
                self.assertEqual(result.returncode, 19 if stage == 'run' else 3)
                self.assertTrue(result.stderr.strip())

    def test_headless_gui_fails_without_launching_docker(self):
        result = self.run_wrapper('-mode', 'gui', 'selected.xpr')
        self.assertEqual(result.returncode, 2)
        self.assertIn('GUI is unavailable', result.stderr)
        self.assertFalse(self.log.exists())

if __name__ == '__main__':
    unittest.main()
