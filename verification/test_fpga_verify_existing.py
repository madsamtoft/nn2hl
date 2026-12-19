"""Saved-build programming must never enter preparation or FPGA build recipes."""
import contextlib
import csv
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from scripts import fpga_verify as verify


class ExistingBuildTest(unittest.TestCase):
    def setUp(self):
        self.previous = Path.cwd()
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        os.chdir(self.temporary.name)
        self.addCleanup(os.chdir, self.previous)
        self.enterContext(patch.dict(os.environ, PIPELINING='0'))
        self.rtl = Path('saved/rtl')
        self.board = Path('saved/vivado/board')
        files = {
            self.rtl / 'ShengtengMiniTop.sv': 'module ShengtengMiniTop; endmodule',
            self.board / 'nn_mnist_int8.bit': 'saved bitstream',
            self.board / 'post_synth.dcp': 'saved synthesis',
            self.board / 'post_route.dcp': 'saved routing',
            self.board / 'project/nn_mnist_int8.xpr': 'saved project',
            self.board / 'reports/route_timing.rpt': 'All user specified timing constraints are met.',
            self.board / 'reports/route_check_timing.rpt': '\n'.join(
                f'checking {check} (0)' for check in verify.TIMING_CHECKS),
            self.board / 'reports/route_methodology.rpt': 'Design State : Fully Routed',
            verify.XDC: 'saved board constraints', verify.ASYNC_IO: 'saved async constraints',
            Path('vectors/reference.json'): '{}',
        }
        for path, content in files.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        args = verify.arguments(['program', '--models', 'mnist', '--parallelisms', '32',
                                 '--build-root', 'saved/vivado', '--rtl-dir', str(self.rtl),
                                 '--dualport', '1', '--port', 'mock-port', '--recoveries', '0'])
        self.campaign = verify.Campaign(args, Path('report'))
        self.campaign.directory.mkdir()
        identity = dict(model='mnist_int8', parallelism=32, top=verify.TOP, profile=verify.PROFILE,
                        clock_input_mhz=50, clock_output_mhz=100, primitive='PLL', baud=args.baud,
                        precision=self.campaign.precision, rtl_sha256=verify.rtl_hashes(self.rtl),
                        input_configuration={'mode': 'quantized'})
        (self.rtl / 'identity.json').write_text(json.dumps(identity))
        (self.rtl / 'elaboration.json').write_text(json.dumps(
            dict(identity=identity, dual_port_activation=True)))
        self.receipt = dict(top=verify.TOP, part=verify.PART, profile=verify.PROFILE,
            model='mnist_int8', sources_top=verify.TOP, synthesized_hierarchy='PASS',
            parallelism='32', pipelining='0', verification_id='original-build-token',
            clock_input_mhz='50', clock_output_mhz='100', primitive='PLL', timing='PASS',
            implementation='PASS', rtl_identity_sha256=verify.sha256(self.rtl / 'identity.json'),
            project=(self.board / 'project/nn_mnist_int8.xpr').as_posix(),
            xdc=verify.XDC.as_posix(), async_io_tcl=verify.ASYNC_IO.as_posix(),
            bitstream_file='nn_mnist_int8.bit')
        self.write_receipt()
        verify.receipt_hashes(self.board)
        self.refs = dict(identity={}, manifest='vectors/reference.json', manifest_sha256='test',
                         manual=True, sample_files=['reference.json'], snapshot={},
                         input_elements=2, output_elements=1,
                         pairs=[dict(index=i, tx=bytes([i, 1]), expected_bytes=bytes([i]),
                                     input=f'input-{i}', expected_reference=f'expected-{i}',
                                     input_sha256='test', expected_sha256='test') for i in (1, 2)])

    def write_receipt(self):
        (self.board / 'build-receipt.txt').write_text(''.join(
            f'{key}={value}\n' for key, value in self.receipt.items()))

    def run_campaign(self, responses=None, exit_code=0):
        self.enterContext(patch.object(self.campaign, 'references', return_value=self.refs))
        self.enterContext(patch.object(self.campaign, 'prepare_model', side_effect=AssertionError('preparation forbidden')))
        self.command = self.enterContext(patch.object(verify, 'run_command', return_value=exit_code))
        self.serial = self.enterContext(patch.object(verify.host.serial, 'Serial'))
        self.transact = self.enterContext(patch.object(verify.host, 'transact',
            side_effect=responses or [(bytes([1]), 100), (bytes([2]), 200)]))
        self.enterContext(patch.object(verify.time, 'sleep'))
        with contextlib.redirect_stdout(io.StringIO()):
            return self.campaign.run()

    def test_programs_saved_build_and_reports_every_vector(self):
        self.assertEqual(self.run_campaign(), 0)
        command = self.command.call_args.args[0]
        self.assertEqual(command[3], 'fpga-program-only')
        self.assertIn(f'FPGA_BUILD_ROOT={Path("saved/vivado").resolve()}', command)
        self.assertIn('DUALPORT=1', command)
        self.assertEqual(self.command.call_count, 1)
        self.assertEqual([call.args[1] for call in self.transact.call_args_list], [b'\x01\x01', b'\x02\x01'])
        report = json.loads(Path('report/summary.json').read_text())
        config = report['configurations'][0]
        self.assertEqual(report['preparations'], [])
        self.assertEqual(config['build_status'], 'REUSED')
        self.assertEqual(config['source_verification_id'], 'original-build-token')
        self.assertEqual(config['programming_status'], 'PASS')
        self.assertEqual(config['passed'], 2)
        self.assertEqual(config['vectors'][1]['actual_model_execution_cycles'], 200)
        self.assertTrue(Path('report/vectors.csv').is_file())
        self.assertTrue(Path('report/mnist/p32/vector-001/summary.json').is_file())

    def test_corrupt_bitstream_never_programs_or_opens_uart(self):
        (self.board / 'nn_mnist_int8.bit').write_text('changed')
        self.assertEqual(self.run_campaign(), 1)
        self.command.assert_not_called()
        self.serial.assert_not_called()

    def test_dualport_mismatch_never_programs(self):
        self.campaign.args.dualport = '0'
        self.assertEqual(self.run_campaign(), 1)
        self.command.assert_not_called()
        self.assertEqual(self.campaign.config['category'], 'build_identity_failure')

    def test_routed_timing_failure_never_programs(self):
        (self.board / 'reports/route_timing.rpt').write_text('Timing failed')
        self.assertEqual(self.run_campaign(), 1)
        self.command.assert_not_called()
        self.assertEqual(self.campaign.config['category'], 'fpga_timing_failure')

    def test_programming_failure_never_opens_uart(self):
        self.assertEqual(self.run_campaign(exit_code=1), 1)
        self.serial.assert_not_called()
        self.assertEqual(self.campaign.config['programming_status'], 'FAIL')

    def test_numerical_mismatch_is_retained_and_next_vector_runs(self):
        self.assertEqual(self.run_campaign(responses=[(b'\xff', 100), (b'\x02', 200)]), 1)
        self.assertEqual(self.transact.call_count, 2)
        self.assertEqual(self.campaign.config['vectors'][0]['mismatches'],
                         [dict(index=0, expected=1, actual=-1)])
        self.assertEqual(self.campaign.config['vectors'][1]['status'], 'PASS')

    def test_missing_references_never_prepares_or_programs(self):
        with patch.object(self.campaign, 'references', side_effect=verify.Failure('invalid_reference_provenance', 'missing')):
            # run_campaign also patches references, so exercise run directly here.
            with patch.object(self.campaign, 'prepare_model') as preparation, \
                    patch.object(verify, 'run_command') as command, \
                    contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(self.campaign.run(), 1)
            preparation.assert_not_called()
            command.assert_not_called()


class SweepWrapperTest(unittest.TestCase):
    def test_axes_aliases_failure_continuation_and_fresh_reports(self):
        source = Path(__file__).resolve().parents[1] / 'fpga_test_sweep.sh'
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            shutil.copy2(source, root / source.name)
            fake_bin = root / 'bin'
            fake_bin.mkdir()
            make = fake_bin / 'make'
            make.write_text('#!/usr/bin/env bash\nprintf "%s\\n" "$*" >> "$CALLS"\n'
                            'for arg in "$@"; do [[ $arg != PARALLELISM=4 ]] || exit 7; done\nexit 0\n')
            make.chmod(0o755)
            env = dict(os.environ, PATH=str(fake_bin) + os.pathsep + os.environ['PATH'],
                       MODELS='mnist gan', PARALLELISMS='1 2 4 8', DUALPORTS='1',
                       PIPELININGS='0 1', LOG_DIR='reports', CALLS=str(root / 'calls'))
            result = subprocess.run(['bash', str(root / source.name), 'UART_PORT=mock'],
                                    env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
            calls = (root / 'calls').read_text().splitlines()
            self.assertEqual(len(calls), 12)
            self.assertTrue(all("DUALPORT=1" in line for line in calls))
            self.assertTrue(all(line.startswith('fpga-verify-existing ') for line in calls))
            self.assertIn('QUANT_MODEL=gan_generator_int8', calls[-1])
            self.assertIn('PARALLELISM=8', calls[-1])
            with (root / 'reports/summary.tsv').open() as stream:
                rows = list(csv.DictReader(stream, delimiter='\t'))
            self.assertEqual(sum(row['status'] == 'FAILED' for row in rows), 4)
            self.assertEqual(sum(row['status'] == 'SKIPPED' for row in rows), 4)
            self.assertIn('[report]', (root / 'reports/summary.md').read_text())
            repeated = subprocess.run(['bash', str(root / source.name)], env=env, capture_output=True)
            self.assertNotEqual(repeated.returncode, 0)
            self.assertEqual(len((root / 'calls').read_text().splitlines()), 12)


if __name__ == '__main__':
    unittest.main()
