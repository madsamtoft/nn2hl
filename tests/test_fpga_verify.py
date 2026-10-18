"""Physical campaign regressions; no JTAG, UART device or Vivado is accessed."""
import contextlib
import csv
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from scripts import fpga_verify as v
from verification import test_reference_provenance as fixtures


class Port:
    def __init__(self, outputs=(b'\x01\x02', b'\x01\x02')):
        self.outputs = iter(outputs)
        self.pending = bytearray()
        self.request = bytearray()
        self.now = 0
        self.transactions = 0
        self.closed = False

    @property
    def in_waiting(self):
        return len(self.pending)

    def write(self, data):
        self.request.extend(data)
        return len(data)

    def flush(self):
        if len(self.request) == 2:
            self.pending.extend(next(self.outputs))
            self.request.clear()
            self.transactions += 1

    def read(self, count):
        self.now += .01
        result = bytes(self.pending[:count])
        del self.pending[:len(result)]
        return result

    def close(self):
        self.closed = True


class CampaignTest(unittest.TestCase):
    def setUp(self):
        self.fixture = fixtures.ReferenceProvenanceTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.root = self.fixture.root
        directory = self.root / 'verification/vectors/fixture_int8'
        directory.parent.mkdir(parents=True)
        self.fixture.directory.rename(directory)
        self.fixture.directory = directory
        self.fixture.manifest_path = directory / 'reference.json'
        old = Path.cwd()
        os.chdir(self.root)
        self.addCleanup(os.chdir, old)
        for path in (v.XDC, v.ASYNC_IO):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('production constraint fixture')
        self.args = v.arguments(['uart', '--models', 'fixture', '--port', 'fake', '--guard', '.02', '--timeout', '.05'])
        self.dest = self.root / 'build/report'
        self.dest.mkdir(parents=True)
        self.calls = []

    def run_campaign(self, port=None, command=None):
        campaign = v.Campaign(self.args, self.dest)
        port = port or Port()
        with contextlib.redirect_stdout(io.StringIO()), patch.object(v.host.serial, 'Serial', return_value=port) as serial, \
                patch.object(v.time, 'monotonic', side_effect=lambda: port.now), \
                patch.object(v, 'run_command', side_effect=command or self.command), patch.object(v.time, 'sleep'):
            status = campaign.run()
        return status, campaign.report, serial

    def command(self, argv, log, timeout, cwd):
        target = argv[3]
        self.calls.append(target)
        log.write_text('mock stage\n')
        settings = dict(a.split('=', 1) for a in argv[4:])
        if target == 'fpga-build':
            rtl = Path(settings['FPGA_RTL_DIR'])
            rtl.mkdir(parents=True)
            (rtl / 'ShengtengMiniTop.sv').write_text('module ShengtengMiniTop; endmodule\n')
            identity = dict(v.model_identity(settings['QUANT_MODEL']), model=settings['QUANT_MODEL'],
                            parallelism=int(settings['PARALLELISM']), top=v.TOP, profile=v.PROFILE,
                            clock_input_mhz=50, clock_output_mhz=100, primitive='PLL', baud=self.args.baud,
                            precision={'requantize_fractional_bits': 32, 'softmax_fractional_bits': 24},
                            rtl_sha256=v.rtl_hashes(rtl))
            (rtl / 'identity.json').write_text(json.dumps(identity))
            board = Path(settings['FPGA_BUILD_ROOT']) / 'board'
            (board / 'reports').mkdir(parents=True)
            (board / ('nn_' + settings['QUANT_MODEL'] + '.bit')).write_bytes(b'configuration-specific bitstream')
            receipt = dict(top=v.TOP, part=v.PART, profile=v.PROFILE, model=settings['QUANT_MODEL'],
                           parallelism=settings['PARALLELISM'], verification_id=settings['FPGA_VERIFICATION_ID'],
                           clock_input_mhz='50', clock_output_mhz='100', primitive='PLL', timing='PASS',
                           implementation='PASS', xdc=str(v.XDC), async_io_tcl=str(v.ASYNC_IO))
            (board / 'build-receipt.txt').write_text('\n'.join(f'{k}={val}' for k, val in receipt.items()))
            (board / 'reports/route_timing.rpt').write_text('All user specified timing constraints are met.')
            (board / 'reports/route_check_timing.rpt').write_text('\n'.join('checking ' + k + ' (0)' for k in (
                'no_clock', 'constant_clock', 'unconstrained_internal_endpoints', 'multiple_clock', 'generated_clocks',
                'loops', 'partial_input_delay', 'partial_output_delay', 'latch_loops')))
            (board / 'reports/route_methodology.rpt').write_text('Design State : Fully Routed')
        return 0

    def test_manifest_pairing_signed_values_and_consecutive_transactions(self):
        status, report, serial = self.run_campaign()
        config = report['configurations'][0]
        self.assertEqual(status, 0)
        self.assertEqual(config['passed'], 2)
        self.assertEqual([r['index'] for r in config['vectors']], [0, 1])
        serial.assert_called_once()
        self.assertEqual(self.calls, [])  # Standalone never builds or programs.
        self.assertIsNone(config['bitstream_sha256'])
        self.assertEqual(config['programming_status'], 'EXTERNAL_UNKNOWN')
        self.assertEqual(v.signed(b'\x80\xff\x7f'), [-128, -1, 127])
        self.assertIsNone(config['vectors'][0]['actual_model_execution_cycles'])
        self.assertEqual(config['vectors'][0]['input_sha256'], self.fixture.manifest['vector_sha256']['input_000.hex'])

    def test_shape_and_element_counts_are_derived(self):
        model = self.fixture.model
        model['inputs'][0]['shape'] = [1, 1, 2]
        model['outputs'][0]['shape'] = [1, 1, 1, 2]
        self.fixture.metadata.write_text(json.dumps(model))
        self.fixture.manifest.update(input_shape=[1, 1, 2], output_shape=[1, 1, 1, 2],
                                     model_sha256=v.sha256(self.fixture.metadata))
        self.fixture.save()
        refs = v.discover('fixture_int8', self.fixture.precision)
        self.assertEqual((refs['input_elements'], refs['output_elements']), (2, 2))

    def test_mismatch_records_all_indices_and_continues(self):
        port = Port((b'\xff\x80', b'\x01\x02'))
        status, report, _ = self.run_campaign(port)
        config = report['configurations'][0]
        self.assertEqual(status, 1)
        self.assertEqual((config['passed'], config['failed'], config['skipped']), (1, 1, 0))
        row = config['vectors'][0]
        self.assertEqual(row['first_mismatch'], {'index': 0, 'expected': 1, 'actual': -1})
        self.assertEqual(row['mismatch_count'], 2)
        self.assertEqual(port.transactions, 2)

    def test_protocol_faults_preserve_bytes_and_skip_without_reprogramming(self):
        for output, category in ((b'', 'uart_timeout'), (b'\x01', 'incomplete_response'),
                                 (b'\x01\x02extra', 'unexpected_extra_data')):
            with self.subTest(category=category):
                # Each invocation needs its own trace directory.
                self.dest = self.root / 'build' / category
                self.dest.mkdir()
                port = Port((output,))
                status, report, _ = self.run_campaign(port)
                config = report['configurations'][0]
                self.assertEqual(status, 1)
                self.assertEqual(config['vectors'][0]['category'], category)
                self.assertEqual(config['vectors'][1]['category'], 'lost_synchronization')
                self.assertEqual(port.transactions, 1)
                trace = Path(config['vectors'][0]['trace'])
                self.assertEqual((trace / 'tx.bin').read_bytes(), b'\x01\x02')
                self.assertEqual((trace / 'rx.bin').read_bytes(), output)
                self.assertTrue((trace / 'events.jsonl').read_text())
                self.assertEqual(self.calls, [])

    def test_invalid_cohort_is_never_sent_or_overwritten(self):
        self.args.mode = 'verify'
        original = self.fixture.manifest_path.read_bytes()
        (self.fixture.directory / 'output_001.hex').unlink()
        status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['category'], 'missing_vector_or_artifact')
        serial.assert_not_called()
        self.assertEqual(self.fixture.manifest_path.read_bytes(), original)
        self.assertEqual(self.calls, [])

    def test_missing_artifacts_are_recorded(self):
        self.fixture.metadata.unlink()
        status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        serial.assert_not_called()
        self.assertEqual(report['configurations'][0]['result'], 'FAIL')

    def test_strict_legacy_gaps_duplicate_and_stale_pairs_rejected(self):
        for key, value in [('test_indices', [1, 0]), ('test_indices', [0, 0]), ('schema_version', 1)]:
            with self.subTest(key=key, value=value):
                original = self.fixture.manifest[key]
                self.fixture.manifest[key] = value
                self.fixture.save()
                with self.assertRaises(v.ProvenanceError):
                    v.discover('fixture_int8', self.fixture.precision)
                self.fixture.manifest[key] = original
        self.fixture.save()
        (self.fixture.directory / 'input_0000.hex').write_bytes(b'01')
        with self.assertRaises(v.ProvenanceError):
            v.discover('fixture_int8', self.fixture.precision)

    def test_complete_pipeline_order_and_reports(self):
        self.args.mode = 'verify'
        status, report, _ = self.run_campaign()
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['fpga-build', 'fpga-program'])
        config = report['configurations'][0]
        self.assertEqual(config['build_status'], 'PASS')
        self.assertEqual(config['timing_status'], 'PASS')
        self.assertEqual(config['programming_records'][0]['bitstream_sha256'], config['bitstream_sha256'])
        for filename in ('summary.md', 'summary.json', 'results.csv', 'vectors.csv', 'fixture/p1/result.json'):
            self.assertTrue((self.dest / filename).is_file(), filename)
        self.assertEqual(json.loads((self.dest / 'summary.json').read_text())['status'], 'PASS')
        self.assertEqual(list(csv.DictReader(io.StringIO((self.dest / 'results.csv').read_text())))[0]['passed'], '2')
        self.assertEqual(len(list(csv.DictReader(io.StringIO((self.dest / 'vectors.csv').read_text())))), 2)

    def test_build_program_failure_stops_uart_and_sweep_continues(self):
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2]
        for failing_target in ('fpga-build', 'fpga-program'):
            with self.subTest(target=failing_target):
                self.dest = self.root / 'build' / failing_target
                self.dest.mkdir()
                self.calls.clear()
                def command(argv, *args):
                    if argv[3] == failing_target and 'PARALLELISM=1' in argv:
                        self.calls.append(argv[3])
                        return 9
                    return self.command(argv, *args)
                status, report, serial = self.run_campaign(command=command)
                first, second = report['configurations']
                self.assertEqual(status, 1)
                self.assertEqual(first['result'], 'FAIL')
                self.assertTrue(all(r['status'] == 'SKIP' for r in first['vectors']))
                self.assertEqual(second['result'], 'PASS')
                serial.assert_called_once()

    def test_wrong_receipt_or_modified_rtl_never_programmed(self):
        self.args.mode = 'verify'
        for mutation in ('receipt', 'rtl', 'timing', 'coverage', 'routing', 'bitstream'):
            with self.subTest(mutation=mutation):
                self.dest = self.root / 'build' / mutation
                self.dest.mkdir()
                self.calls.clear()
                def command(argv, *args):
                    result = self.command(argv, *args)
                    if argv[3] == 'fpga-build':
                        base = self.dest / 'fixture/p1'
                        files = {'receipt': base / 'vivado/board/build-receipt.txt',
                                 'rtl': base / 'rtl/ShengtengMiniTop.sv',
                                 'timing': base / 'vivado/board/reports/route_timing.rpt',
                                 'coverage': base / 'vivado/board/reports/route_check_timing.rpt',
                                 'routing': base / 'vivado/board/reports/route_methodology.rpt',
                                 'bitstream': base / 'vivado/board/nn_fixture_int8.bit'}
                        if mutation == 'bitstream':
                            files[mutation].unlink()
                        else:
                            files[mutation].write_text('wrong model or incomplete build')
                    return result
                status, report, serial = self.run_campaign(command=command)
                self.assertEqual(status, 1)
                serial.assert_not_called()
                self.assertNotIn('fpga-program', self.calls)

    def test_bitstream_changed_after_validation_rejected(self):
        self.args.mode = 'verify'
        original = v.Campaign.program
        def changed(campaign, recovery=False):
            Path(campaign.config['bitstream']).write_bytes(b'wrong configuration')
            return original(campaign, recovery)
        with patch.object(v.Campaign, 'program', changed):
            status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['category'], 'build_identity_failure')
        serial.assert_not_called()
        self.assertNotIn('fpga-program', self.calls)

    def test_bounded_sram_recovery_then_next_vector(self):
        self.args.mode = 'verify'
        ports = [Port((b'',)), Port((b'\x01\x02',))]
        campaign = v.Campaign(self.args, self.dest)
        now = [0]
        def tick():
            now[0] += .01
            return now[0]
        with contextlib.redirect_stdout(io.StringIO()), patch.object(v.host.serial, 'Serial', side_effect=ports), \
                patch.object(v.time, 'monotonic', side_effect=tick), patch.object(v.time, 'sleep'), \
                patch.object(v, 'run_command', side_effect=self.command):
            status = campaign.run()
        c = campaign.report['configurations'][0]
        self.assertEqual(status, 1)  # Recovery never conceals the failed vector.
        self.assertEqual([r['status'] for r in c['vectors']], ['FAIL', 'PASS'])
        self.assertEqual(c['recoveries'][0]['status'], 'PASS')
        self.assertEqual(self.calls, ['fpga-build', 'fpga-program', 'fpga-program'])
        self.assertTrue(c['programming_records'][1]['recovery'])

    def test_recovery_budget_exhaustion_skips_remaining_vectors(self):
        self.args.mode = 'verify'
        self.fixture.manifest.update(tests=3, test_indices=[0, 1, 2])
        for relative in fixtures.p.vector_paths(self.fixture.model, 3):
            target = self.fixture.directory / relative
            if not target.exists():
                target.write_text('01\n02\n')
            self.fixture.manifest['vector_sha256'][relative.as_posix()] = v.sha256(target)
        self.fixture.save()
        ports = [Port((b'',)), Port((b'',))]
        now = [0]
        def tick():
            now[0] += .01
            return now[0]
        campaign = v.Campaign(self.args, self.dest)
        with contextlib.redirect_stdout(io.StringIO()), patch.object(v.host.serial, 'Serial', side_effect=ports), \
                patch.object(v.time, 'monotonic', side_effect=tick), patch.object(v.time, 'sleep'), \
                patch.object(v, 'run_command', side_effect=self.command):
            self.assertEqual(campaign.run(), 1)
        c = campaign.report['configurations'][0]
        self.assertEqual([r['status'] for r in c['vectors']], ['FAIL', 'FAIL', 'SKIP'])
        self.assertEqual(len(c['recoveries']), 1)
        self.assertEqual(self.calls.count('fpga-program'), 2)

    def test_failed_recovery_skips_remaining_vectors(self):
        self.args.mode = 'verify'
        def command(argv, *args):
            if self.calls.count('fpga-program') == 1 and argv[3] == 'fpga-program':
                self.calls.append('fpga-program')
                return 4
            return self.command(argv, *args)
        status, report, _ = self.run_campaign(Port((b'',)), command=command)
        c = report['configurations'][0]
        self.assertEqual(status, 1)
        self.assertEqual(c['recoveries'][0]['status'], 'FAIL')
        self.assertEqual(c['vectors'][1]['status'], 'SKIP')

    def test_missing_reference_uses_deterministic_preparation_then_validates(self):
        self.args.mode = 'verify'
        saved = {p.relative_to(self.fixture.directory): p.read_bytes() for p in self.fixture.directory.rglob('*') if p.is_file()}
        import shutil
        shutil.rmtree(self.fixture.directory)
        def command(argv, log, timeout, cwd):
            if argv[3] == 'reference':
                self.calls.append('reference')
                self.assertIn('REFERENCE_PREPARE_ONLY=1', argv)
                self.assertIn('REFERENCE_SEED=0', argv)
                for relative, data in saved.items():
                    target = self.fixture.directory / relative
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(data)
                return 0
            return self.command(argv, log, timeout, cwd)
        status, _, _ = self.run_campaign(command=command)
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['reference', 'fpga-build', 'fpga-program'])

    def test_serial_open_failure_is_recorded_and_remaining_vectors_skipped(self):
        with patch.object(v.host.serial, 'Serial', side_effect=OSError('port disconnected')):
            campaign = v.Campaign(self.args, self.dest)
            with contextlib.redirect_stdout(io.StringIO()):
                status = campaign.run()
        self.assertEqual(status, 1)
        rows = campaign.report['configurations'][0]['vectors']
        self.assertEqual(rows[0]['category'], 'serial_port_failure')
        self.assertEqual(rows[1]['category'], 'lost_synchronization')

    def test_reference_preparation_failure_prevents_build(self):
        self.args.mode = 'verify'
        import shutil
        shutil.rmtree(self.fixture.directory)
        status, report, serial = self.run_campaign(command=lambda *args: 8)
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['category'], 'reference_preparation_failure')
        serial.assert_not_called()

    def test_unsupported_and_serial_failure_are_explicit(self):
        self.args.parallelisms = [8]
        status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['result'], 'UNSUPPORTED')
        serial.assert_not_called()

    def test_existing_report_directory_is_never_reused(self):
        with self.assertRaises(FileExistsError), patch.object(v.host.serial, 'Serial') as serial:
            v.main(['uart', '--models', 'fixture', '--report-dir', str(self.dest)])
        serial.assert_not_called()

    def test_unexpected_configuration_exception_is_logged_and_sweep_continues(self):
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2]
        def command(argv, *args):
            if 'PARALLELISM=1' in argv:
                raise RuntimeError('unexpected infrastructure error')
            return self.command(argv, *args)
        status, report, _ = self.run_campaign(command=command)
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['category'], 'artifact_or_infrastructure_failure')
        self.assertIn('RuntimeError', Path(report['configurations'][0]['error_log']).read_text())
        self.assertEqual(report['configurations'][1]['result'], 'PASS')

    def test_lock_and_interruption_preserve_checkpoint(self):
        with v.hardware_lock(self.root):
            status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        serial.assert_not_called()
        self.assertEqual(report['status'], 'FAIL')
        self.dest = self.root / 'build/interrupted'
        self.dest.mkdir()
        with patch.object(v.host, 'transact', side_effect=KeyboardInterrupt):
            status, report, _ = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(report['status'], 'INTERRUPTED')
        self.assertFalse((self.root / 'build/fpga-verification.lock').exists())
        self.assertEqual(json.loads((self.dest / 'summary.json').read_text())['status'], 'INTERRUPTED')


class SelectionTest(unittest.TestCase):
    def test_only_ch340_is_autoselected_and_override_is_explicit(self):
        digilent = SimpleNamespace(device='jtag', vid=0x0403, pid=0x6010)
        ch340 = SimpleNamespace(device='uart', vid=0x1A86, pid=0x7523)
        self.assertEqual(v.select_port(ports=[digilent, ch340]), 'uart')
        self.assertEqual(v.select_port('explicit', []), 'explicit')
        for ports in ([], [digilent], [ch340, ch340]):
            with self.assertRaises(v.Failure):
                v.select_port(ports=ports)

    def test_names_gan_and_quantized_names(self):
        self.assertEqual(v.resolve_model('mnist'), 'mnist_int8')
        self.assertEqual(v.resolve_model('gan'), 'gan_generator_int8')
        self.assertEqual(v.resolve_model('gan_generator_int8'), 'gan_generator_int8')
        with self.assertRaises(v.Failure):
            v.resolve_model('../escape')

    def test_subprocess_failure_and_timeout_are_not_success(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / 'stage.log'
            self.assertEqual(v.run_command([sys.executable, '-c', 'raise SystemExit(7)'], log, 2, directory), 7)
            with self.assertRaises(subprocess.TimeoutExpired):
                v.run_command([sys.executable, '-c', 'import time; time.sleep(30)'], log, .05, directory)


if __name__ == '__main__':
    unittest.main()
