"""Physical campaign regressions; no JTAG, UART device or Vivado is accessed."""
import contextlib
import csv
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from scripts import fpga_verify as v
from verification import test_reference_provenance as fixtures


def packet(output, cycles=0xfedcba9876543210):
    return output + cycles.to_bytes(8, 'little')


class Port:
    def __init__(self, outputs=None):
        if outputs is None:
            outputs = (packet(b'\x01\x02', 0xfedcba9876543210), packet(b'\x01\x02', 0x123456789abcdef0))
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
        self.fixture.model.update(name='fixture_int8', source='fixture_int8.onnx')
        self.fixture.metadata.write_text(json.dumps(self.fixture.model))
        self.fixture.manifest['model_sha256'] = v.sha256(self.fixture.metadata)
        self.fixture.save()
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
            if settings.get('PIPELINING') == '1':
                bypass = dict(kind='bypass', inputs=0, radix=0, levels=[], depth=0)
                plan = dict(version=32, structures={},
                    read_schedule=dict(representative_distribution=bypass, preparation_depth=0, tag_overlap=0, completion_alignment=0,
                                       completion_from_issue=False), shared_requantize_skid_slots=0, architecture=dict(write=bypass, control=bypass, fabric_write_latency=0, fabric_write_capacity=0,
                    registered_write_admission=False, control_group_size=0, local_control_latency=0),
                    write_candidate_refill_interval=1, conv_result_addresses_in_logic=False, enabled=True, depth=0, stage_count=0, boundaries=[],
                    additional_read_latency=0, additional_write_latency=0, registered_write_completion=False, registered_read_admission=False,
                    read_classification_format='none', data_width=8, ram_response_data_groups=0,
                    estimated_response_connections=0, estimated_read_initialization_terms=0,
                    candidate_mask_control=dict(ownership='none', local_groups=0, exclusion_lanes_per_group=0,
                        reused_valid_bits=0, additional_register_bits=0, additional_latency=0),
                    stage_control=dict(groups=bypass, scalar_instances=[1], total_scalar_instances=1, boundaries=[],
                        registered_start=False, additional_launch_latency=0),
                    result_delivery=[dict(stage=0, scalar_instances=1, nodes=[], additional_latency=0)],
                    replay_delivery=[], operand_delivery=[])
                (rtl / 'memory-pipeline.json').write_text(json.dumps(plan))
            identity = dict(v.model_identity(settings['QUANT_MODEL']), model=settings['QUANT_MODEL'],
                            parallelism=int(settings['PARALLELISM']), top=v.TOP, profile=v.PROFILE,
                            clock_input_mhz=50, clock_output_mhz=100, primitive='PLL', baud=self.args.baud,
                            input_configuration={'mode': 'quantized'},
                            precision={'requantize_fractional_bits': 32, 'softmax_fractional_bits': 24},
                            rtl_sha256=v.rtl_hashes(rtl))
            identity.update(v.pipeline_identity(rtl, settings.get('PIPELINING') == '1'))
            (rtl / 'identity.json').write_text(json.dumps(identity))
            board = Path(settings['FPGA_BUILD_ROOT']) / 'board'
            (board / 'reports').mkdir(parents=True)
            (board / ('nn_' + settings['QUANT_MODEL'] + '.bit')).write_bytes(b'configuration-specific bitstream')
            receipt = dict(top=v.TOP, design_name='design_1', sources_top=v.TOP, synthesized_hierarchy='PASS',
                           part=v.PART, profile=v.PROFILE, model=settings['QUANT_MODEL'],
                           parallelism=settings['PARALLELISM'], verification_id=settings['FPGA_VERIFICATION_ID'],
                           clock_input_mhz='50', clock_output_mhz='100', primitive='PLL', timing='PASS',
                           implementation='PASS', xdc=str(v.XDC), async_io_tcl=str(v.ASYNC_IO))
            receipt['pipelining'] = settings.get('PIPELINING', '0')
            (board / 'project').mkdir()
            (board / 'project' / ('nn_' + settings['QUANT_MODEL'] + '.xpr')).write_text('mock persistent project')
            receipt.update(rtl_identity_sha256=v.sha256(rtl / 'identity.json'),
                           project=(board / 'project' / ('nn_' + settings['QUANT_MODEL'] + '.xpr')).as_posix(),
                           bitstream_sha256=v.sha256(board / ('nn_' + settings['QUANT_MODEL'] + '.bit')))
            (board / 'build-receipt.txt').write_text('\n'.join(f'{k}={val}' for k, val in receipt.items()))
            (board / 'reports/route_timing.rpt').write_text('All user specified timing constraints are met.')
            (board / 'reports/route_check_timing.rpt').write_text('\n'.join('checking ' + k + ' (0)' for k in (
                'no_clock', 'constant_clock', 'unconstrained_internal_endpoints', 'multiple_clock', 'generated_clocks',
                'loops', 'partial_input_delay', 'partial_output_delay', 'latch_loops')))
            (board / 'reports/route_methodology.rpt').write_text('Design State : Fully Routed')
        return 0

    def sweep_command(self, failures=('timing',), mutation=None):
        """Produce isolated build artifacts without Make, Vivado or hardware."""
        self.build_settings = []
        self.program_settings = []
        def command(argv, log, timeout, cwd):
            settings = dict(a.split('=', 1) for a in argv[4:])
            if argv[3] == 'fpga-program':
                self.program_settings.append(settings)
                return self.command(argv, log, timeout, cwd)
            if argv[3] != 'fpga-build':
                self.fail('Fallback must not prepare artifacts or regenerate references')
            self.build_settings.append(settings)
            self.command(argv, log, timeout, cwd)
            board = Path(settings['FPGA_BUILD_ROOT']) / 'board'
            kind = failures[len(self.build_settings) - 1] if len(self.build_settings) <= len(failures) else None
            timing = board / 'reports/route_timing.rpt'
            (board / 'reports/route_utilization.rpt').write_text(
                '| Slice LUTs | 123 |\n| Slice Registers | 234 |\n| DSPs | 3 |\n| Block RAM Tile | 4.5 |\n')
            if kind:
                log.write_text('Vivado build failed: Timing failed. See reports/route_timing.rpt.\n')
                timing.write_text('WNS(ns) TNS(ns) TNS Failing Endpoints TNS Total Endpoints WHS(ns) THS(ns)\n'
                                  '------- -------\n' +
                                  ('0.1 0 0 100 -0.2 -2 2 100 0.1 0 0 100\n' if kind == 'hold' else
                                   '-0.2 -2 2 100 0.1 0 0 100 0.1 0 0 100\n') +
                                  'Timing constraints are not met.\n')
                if kind == 'synthesis':
                    log.write_text('Vivado run synth_1 failed\n')
                elif kind == 'crash':
                    log.write_text('Vivado crashed\n')
                elif kind == 'missing':
                    timing.unlink()
                elif kind == 'routing':
                    (board / 'reports/route_methodology.rpt').write_text('Design State : Placed')
                elif kind == 'coverage':
                    (board / 'reports/route_check_timing.rpt').write_text('checking no_clock (1)')
                elif kind == 'pulse':
                    timing.write_text(timing.read_text().replace('-0.2 -2 2 100 0.1 0 0 100 0.1 0 0 100',
                                                               '0.1 0 0 100 0.1 0 0 100 -0.2 -2 2 100'))
                # Match the production failure cleanup; retain report/project evidence.
                (board / 'build-receipt.txt').unlink()
                (board / ('nn_' + settings['QUANT_MODEL'] + '.bit')).unlink()
            else:
                timing.write_text('WNS(ns) TNS(ns) TNS Failing Endpoints TNS Total Endpoints WHS(ns) THS(ns)\n'
                                  '------- -------\n0.2 0 0 100 0.1 0 0 100 0.1 0 0 100\n'
                                  'All user specified timing constraints are met.\n')
            if mutation:
                mutation(settings, board)
            return 2 if kind else 0
        return command

    def test_sweep_unpipelined_pass_has_no_fallback(self):
        self.args.mode = 'sweep'
        with patch.dict(os.environ, {'PIPELINING': '1'}):
            status, report, _ = self.run_campaign(command=self.sweep_command(()))
        c = report['configurations'][0]
        self.assertEqual(status, 0)
        self.assertEqual([s['PIPELINING'] for s in self.build_settings], ['0'])
        self.assertFalse(c['required_pipelining'])
        self.assertEqual(len(c['build_attempts']), 1)
        self.assertEqual(c['build_attempts'][0]['metrics']['wns'], .2)

    def test_sweep_timing_fallback_isolated_selected_and_references_frozen(self):
        self.args.mode = 'sweep'
        original = {p: p.read_bytes() for p in self.fixture.directory.rglob('*') if p.is_file()}
        status, report, _ = self.run_campaign(command=self.sweep_command())
        c = report['configurations'][0]
        first, second = c['build_attempts']
        self.assertEqual(status, 0)
        self.assertEqual([a['build_status'] for a in c['build_attempts']], ['FAIL', 'PASS'])
        self.assertEqual(first['category'], 'fpga_timing_failure')
        self.assertEqual(first['metrics']['wns'], -.2)
        self.assertEqual(first['metrics']['tns'], -2)
        self.assertEqual({k: first['metrics'][k] for k in ('lut', 'ff', 'dsp', 'bram')},
                         dict(lut=123, ff=234, dsp=3, bram=4.5))
        self.assertTrue(c['required_pipelining'])
        self.assertEqual(c['selected_implementation'], second['directory'])
        for key in ('FPGA_RTL_DIR', 'FPGA_BUILD_ROOT', 'FPGA_MESSAGE_DIR', 'FPGA_VERIFICATION_ID'):
            self.assertNotEqual(self.build_settings[0][key], self.build_settings[1][key])
            self.assertEqual(self.program_settings[0][key], self.build_settings[1][key])
        self.assertEqual(self.program_settings[0]['PIPELINING'], '1')
        self.assertTrue(c['build_identity']['memory_pipeline']['enabled'])
        self.assertEqual(c['build_receipt']['pipelining'], '1')
        self.assertEqual(c['verification_id'], second['verification_id'])
        self.assertEqual(c['bitstream_sha256'], v.sha256(c['bitstream']))
        self.assertTrue(Path(c['bitstream']).is_relative_to(self.dest / second['directory']))
        self.assertNotEqual(first['verification_id'], second['verification_id'])
        self.assertTrue((self.dest / first['directory'] / 'vivado/board/reports/route_timing.rpt').is_file())
        self.assertEqual({p: p.read_bytes() for p in self.fixture.directory.rglob('*') if p.is_file()}, original)
        self.assertEqual(self.calls, ['fpga-build', 'fpga-build', 'fpga-program'])
        self.assertIn('Pipelining', (self.dest / 'summary.md').read_text())

    def test_sweep_both_timing_attempts_fail(self):
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2]
        status, report, serial = self.run_campaign(command=self.sweep_command(('timing', 'hold')))
        self.assertEqual(status, 1)
        c = report['configurations'][0]
        self.assertEqual([a['timing_status'] for a in c['build_attempts']], ['FAIL', 'FAIL'])
        self.assertEqual(c['build_attempts'][1]['metrics']['whs'], -.2)
        self.assertNotIn('selected_implementation', c)
        self.assertEqual(report['configurations'][1]['result'], 'PASS')
        self.assertEqual([s['PARALLELISM'] for s in self.program_settings], ['2'])
        serial.assert_called_once()

    def test_sweep_hold_failure_retries_successfully(self):
        self.args.mode = 'sweep'
        status, report, _ = self.run_campaign(command=self.sweep_command(('hold',)))
        self.assertEqual(status, 0)
        self.assertTrue(report['configurations'][0]['required_pipelining'])

    def test_sweep_timeout_with_timing_reports_does_not_retry(self):
        self.args.mode = 'sweep'
        build = self.sweep_command()
        def command(argv, log, timeout, cwd):
            build(argv, log, timeout, cwd)
            raise subprocess.TimeoutExpired(argv, timeout)
        status, report, serial = self.run_campaign(command=command)
        self.assertEqual(status, 1)
        self.assertEqual(len(report['configurations'][0]['build_attempts']), 1)
        serial.assert_not_called()

    def test_sweep_reference_mutation_stops_fallback_build(self):
        self.args.mode = 'sweep'
        def mutate(settings, board):
            (self.fixture.directory / 'input_000.hex').write_text('ff\n02\n')
        status, report, serial = self.run_campaign(command=self.sweep_command(mutation=mutate))
        self.assertEqual(status, 1)
        self.assertEqual(len(self.build_settings), 1)
        self.assertEqual(report['configurations'][0]['category'], 'invalid_reference_provenance')
        self.assertEqual(self.program_settings, [])
        self.assertEqual(self.calls, ['fpga-build'])
        serial.assert_not_called()

    def test_sweep_unrelated_failure_never_retries(self):
        self.args.mode = 'sweep'
        for failure in ('synthesis', 'crash', 'missing', 'routing', 'coverage', 'pulse'):
            with self.subTest(failure=failure):
                self.dest = self.root / 'build' / failure
                self.dest.mkdir()
                status, report, serial = self.run_campaign(command=self.sweep_command((failure,)))
                self.assertEqual(status, 1)
                self.assertEqual(len(report['configurations'][0]['build_attempts']), 1)
                self.assertEqual(self.program_settings, [])
                serial.assert_not_called()

    def test_sweep_explicitly_disabled_fallback(self):
        self.args = v.arguments(['sweep', '--models', 'fixture', '--no-timing-fallback'])
        status, report, serial = self.run_campaign(command=self.sweep_command())
        self.assertEqual(status, 1)
        self.assertEqual(len(report['configurations'][0]['build_attempts']), 1)
        serial.assert_not_called()

    def test_sweep_retry_rejects_wrong_pipeline_identity_and_receipt(self):
        self.args.mode = 'sweep'
        for kind in ('identity', 'receipt'):
            with self.subTest(kind=kind):
                self.dest = self.root / 'build' / kind
                self.dest.mkdir()
                def mutate(settings, board):
                    if settings['PIPELINING'] == '1':
                        if kind == 'identity':
                            path = Path(settings['FPGA_RTL_DIR']) / 'identity.json'
                            identity = json.loads(path.read_text())
                            identity.pop('memory_pipeline')
                            path.write_text(json.dumps(identity))
                        else:
                            path = board / 'build-receipt.txt'
                            path.write_text(path.read_text().replace('pipelining=1', 'pipelining=0'))
                status, report, serial = self.run_campaign(command=self.sweep_command(mutation=mutate))
                self.assertEqual(status, 1)
                self.assertEqual(report['configurations'][0]['build_attempts'][1]['category'], 'build_identity_failure')
                self.assertEqual(self.program_settings, [])
                serial.assert_not_called()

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
        self.assertEqual([r['actual_model_execution_cycles'] for r in config['vectors']],
                         [0xfedcba9876543210, 0x123456789abcdef0])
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
        port = Port((packet(b'\xff\x80'), packet(b'\x01\x02', 7)))
        status, report, _ = self.run_campaign(port)
        config = report['configurations'][0]
        self.assertEqual(status, 1)
        self.assertEqual((config['passed'], config['failed'], config['skipped']), (1, 1, 0))
        row = config['vectors'][0]
        self.assertEqual(row['first_mismatch'], {'index': 0, 'expected': 1, 'actual': -1})
        self.assertEqual(row['mismatch_count'], 2)
        self.assertEqual(row['mismatches'], [row['first_mismatch'], {'index': 1, 'expected': 2, 'actual': -128}])
        csv_row = list(csv.DictReader(io.StringIO((self.dest / 'vectors.csv').read_text())))[0]
        self.assertEqual(json.loads(csv_row['mismatches']), row['mismatches'])
        self.assertEqual(row['actual_model_execution_cycles'], 0xfedcba9876543210)
        self.assertEqual(int(csv_row['actual_model_execution_cycles']), row['actual_model_execution_cycles'])
        self.assertEqual(len(row['received_output']), 2)
        self.assertEqual(config['vectors'][1]['actual_model_execution_cycles'], 7)
        self.assertEqual(port.transactions, 2)

    def test_protocol_faults_preserve_bytes_and_skip_without_reprogramming(self):
        for output, category in ((b'', 'uart_timeout'), (b'\x01', 'incomplete_response'),
                                 (b'\x01\x02', 'incomplete_response'),
                                 (b'\x01\x02\x34', 'incomplete_response'),
                                 (packet(b'\x01\x02') + b'extra', 'unexpected_extra_data')):
            with self.subTest(category=category):
                # Each invocation needs its own trace directory.
                self.dest = self.root / 'build' / f'{category}-{len(output)}'
                self.dest.mkdir()
                port = Port((output,))
                status, report, _ = self.run_campaign(port)
                config = report['configurations'][0]
                self.assertEqual(status, 1)
                self.assertEqual(config['vectors'][0]['category'], category)
                self.assertIsNone(config['vectors'][0]['actual_model_execution_cycles'])
                self.assertLessEqual(len(config['vectors'][0]['received_output']), 2)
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
        self.assertEqual(report['configurations'][0]['category'], 'invalid_reference_provenance')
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
        self.assertEqual(config['build_receipt']['top'], v.TOP)
        self.assertEqual(config['build_receipt']['design_name'], 'design_1')
        self.assertEqual(config['programming_records'][0]['bitstream_sha256'], config['bitstream_sha256'])
        for filename in ('summary.md', 'summary.json', 'results.csv', 'vectors.csv', 'fixture/p1/result.json'):
            self.assertTrue((self.dest / filename).is_file(), filename)
        saved = json.loads((self.dest / 'summary.json').read_text())
        self.assertEqual(saved['status'], 'PASS')
        self.assertEqual(saved['configurations'][0]['vectors'][0]['actual_model_execution_cycles'], 0xfedcba9876543210)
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

    def test_incorrect_receipt_configuration_is_rejected_despite_valid_design_name(self):
        self.args.mode = 'verify'
        for key, wrong in (('top', 'FPGATop'), ('sources_top', 'FPGATop'), ('model', 'other_int8'),
                           ('parallelism', '4'), ('synthesized_hierarchy', 'FAIL'), ('timing', 'FAIL')):
            with self.subTest(key=key):
                self.dest = self.root / f'build/wrong-{key}'
                self.dest.mkdir()
                self.calls.clear()
                def command(argv, *args):
                    result = self.command(argv, *args)
                    if argv[3] == 'fpga-build':
                        path = self.dest / 'fixture/p1/vivado/board/build-receipt.txt'
                        receipt = dict(line.split('=', 1) for line in path.read_text().splitlines())
                        receipt[key] = wrong
                        path.write_text('\n'.join(f'{k}={value}' for k, value in receipt.items()))
                    return result
                status, report, serial = self.run_campaign(command=command)
                self.assertEqual(status, 1)
                self.assertEqual(report['configurations'][0]['category'], 'build_identity_failure')
                serial.assert_not_called()
                self.assertNotIn('fpga-program', self.calls)

    def test_bounded_sram_recovery_then_next_vector(self):
        self.args.mode = 'verify'
        ports = [Port((b'',)), Port((packet(b'\x01\x02'),))]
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

    def test_uart_missing_and_empty_directories_never_generate_references(self):
        shutil.rmtree(self.fixture.directory)
        for mode in ('uart',):
            for empty in (False, True):
                with self.subTest(mode=mode, empty=empty):
                    self.args.mode = mode
                    self.dest = self.root / f'build/{mode}-{empty}'
                    self.dest.mkdir()
                    if empty:
                        self.fixture.directory.mkdir()
                    status, report, serial = self.run_campaign()
                    config = report['configurations'][0]
                    self.assertEqual(status, 1)
                    self.assertEqual((config['discovered'], config['passed'], config['failed'], config['skipped']), (0, 0, 0, 0))
                    self.assertIn('No valid reference vectors', config['error'])
                    self.assertIn('make reference-only MODEL=fixture_int8 TEST_VECTORS=<count>', config['error'])
                    serial.assert_not_called()
                    self.assertEqual(self.calls, [])
                    if empty:
                        self.fixture.directory.rmdir()

    def test_serial_open_failure_is_recorded_and_remaining_vectors_skipped(self):
        with patch.object(v.host.serial, 'Serial', side_effect=OSError('port disconnected')):
            campaign = v.Campaign(self.args, self.dest)
            with contextlib.redirect_stdout(io.StringIO()):
                status = campaign.run()
        self.assertEqual(status, 1)
        rows = campaign.report['configurations'][0]['vectors']
        self.assertEqual(rows[0]['category'], 'serial_port_failure')
        self.assertEqual(rows[1]['category'], 'lost_synchronization')

    def cohort(self, count):
        self.fixture.directory.mkdir(parents=True, exist_ok=True)
        for path in self.fixture.directory.rglob('*.hex'):
            path.unlink()
        hashes = {}
        # Create vectors in reverse order with distinct expected values: pairing
        # by directory iteration or sorting unrelated lists cannot pass.
        for relative in reversed(list(fixtures.p.vector_paths(self.fixture.model, count))):
            target = self.fixture.directory / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(f'{int(relative.stem.split("_")[-1]) % 256:02x}\n02\n')
            hashes[relative.as_posix()] = v.sha256(target)
        self.fixture.manifest.update(tests=count, test_indices=list(range(count)), vector_sha256=hashes)
        self.fixture.save()

    def test_one_ten_and_arbitrary_counts_verify_every_pair_in_each_mode(self):
        for mode in ('uart', 'verify', 'sweep'):
            for count in (1, 5, 10, 20):
                with self.subTest(mode=mode, count=count):
                    self.cohort(count)
                    self.args.mode = mode
                    self.dest = self.root / f'build/{mode}-{count}'
                    self.dest.mkdir()
                    port = Port(packet(bytes([i, 2])) for i in range(count))
                    status, report, _ = self.run_campaign(port)
                    config = report['configurations'][0]
                    self.assertEqual(status, 0)
                    self.assertEqual((config['discovered'], config['passed'], config['failed'], config['skipped']), (count, count, 0, 0))
                    self.assertEqual([row['index'] for row in config['vectors']], list(range(count)))
                    self.assertEqual(port.transactions, count)
                    if mode != 'uart':
                        prep = report['preparations'][0]
                        self.assertEqual([prep[k] for k in ('training', 'extraction', 'references')], ['reused'] * 3)
                        self.assertEqual(prep['vector_count'], count)

    def test_sweep_discovers_each_model_once_and_reuses_identities_and_hashes(self):
        self.cohort(17)
        self.args.mode = 'sweep'
        self.args.models = ['fixture', 'other']
        self.args.parallelisms = [1, 2, 4]
        shutil.copytree(self.root / 'artifacts/fixture_int8', self.root / 'artifacts/other_int8')
        shutil.copyfile(self.root / 'artifacts/fixture_int8.onnx', self.root / 'artifacts/other_int8.onnx')
        shutil.copytree(self.fixture.directory, self.fixture.directory.parent / 'other_int8')
        metadata = self.root / 'artifacts/other_int8/model.json'
        metadata.write_text(json.dumps(dict(self.fixture.model, name='other_int8', source='other_int8.onnx')))
        manifest = dict(self.fixture.manifest, model='other_int8', model_sha256=v.sha256(metadata))
        (self.fixture.directory.parent / 'other_int8/reference.json').write_text(json.dumps(manifest))
        with patch.object(v, 'discover', wraps=v.discover) as discover, \
                patch.object(v, 'validate_references', wraps=v.validate_references) as validate:
            status, report, _ = self.run_campaign(Port(packet(bytes([i, 2])) for _ in range(6) for i in range(17)))
        self.assertEqual(status, 0)
        self.assertEqual(discover.call_count, 2)
        self.assertEqual(validate.call_count, 2)
        for start in (0, 3):
            configs = report['configurations'][start:start + 3]
            cohorts = [[(r['index'], r['input_sha256'], r['expected_sha256'], r['expected_output'])
                        for r in c['vectors']] for c in configs]
            self.assertEqual(cohorts[0], cohorts[1])
            self.assertEqual(cohorts[1], cohorts[2])
            self.assertEqual({c['reference_manifest_sha256'] for c in configs}, {configs[0]['reference_manifest_sha256']})
            self.assertTrue(all(c['discovered'] == c['passed'] == 17 for c in configs))

    def test_invalid_cohort_is_validated_once_across_parallelisms(self):
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2, 4]
        self.fixture.weight.write_text('FF\n')
        with patch.object(v, 'discover', wraps=v.discover) as discover:
            status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(discover.call_count, 1)
        self.assertTrue(all(c['category'] == 'invalid_reference_provenance' for c in report['configurations']))
        serial.assert_not_called()
        self.assertEqual(self.calls, [])

    def preparation_command(self):
        """Stand in for existing Make recipes, producing real strict fixtures."""
        artifacts = {p.relative_to(self.fixture.artifacts): p.read_bytes()
                     for p in self.fixture.artifacts.rglob('*') if p.is_file()}
        def command(argv, log, timeout, cwd):
            target = argv[3]
            settings = dict(a.split('=', 1) for a in argv[4:])
            if target in ('train', 'extract', 'reference-only'):
                self.calls.append(target)
                log.write_text('mock preparation stage\n')
                if target in ('train', 'extract'):
                    for name, contents in artifacts.items():
                        if (target == 'train') == (name.suffix == '.onnx'):
                            path = self.fixture.artifacts / name
                            path.parent.mkdir(parents=True, exist_ok=True)
                            path.write_bytes(contents)
                else:
                    self.assertEqual(settings['REFERENCE_SOURCE'], 'integer')
                    self.assertEqual(settings['LEGACY_REFERENCES'], 'false')
                    self.cohort(int(settings['TEST_VECTORS']))
                    self.fixture.manifest['seed'] = int(settings['REFERENCE_SEED'])
                    self.fixture.save()
                return 0
            return self.command(argv, log, timeout, cwd)
        return command

    def test_clean_preparation_once_and_identical_generated_references_across_parallelisms(self):
        command = self.preparation_command()
        shutil.rmtree(self.fixture.artifacts)
        shutil.rmtree(self.fixture.directory)
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2, 4]
        status, report, _ = self.run_campaign(Port(packet(bytes([i, 2])) for _ in range(3) for i in range(10)), command)
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['train', 'extract', 'reference-only'] + ['fpga-build', 'fpga-program'] * 3)
        self.assertEqual(len(report['preparations']), 1)
        prep = report['preparations'][0]
        self.assertEqual([prep[k] for k in ('training', 'extraction', 'references')], ['generated'] * 3)
        self.assertEqual(prep['vector_count'], 10)
        self.assertEqual(prep['reference_manifest_sha256'], v.sha256(self.fixture.manifest_path))
        self.assertEqual(prep['artifact_sha256'][str(self.fixture.onnx.relative_to(self.root))], v.sha256(self.fixture.onnx))
        cohorts = [[(r['index'], r['input_sha256'], r['expected_sha256']) for r in c['vectors']]
                   for c in report['configurations']]
        self.assertEqual(cohorts[0], cohorts[1])
        self.assertEqual(cohorts[0], cohorts[2])
        self.assertEqual({c['reference_manifest_sha256'] for c in report['configurations']},
                         {prep['reference_manifest_sha256']})
        self.assertEqual(len(prep['stages']), 3)
        self.assertTrue(all(Path(stage['log']).read_text() for stage in prep['stages']))
        self.assertEqual(json.loads((self.dest / 'fixture/preparation/result.json').read_text()), prep)
        rows = list(csv.DictReader(io.StringIO((self.dest / 'results.csv').read_text())))
        self.assertTrue(all(r['references'] == 'generated' and r['discovered'] == '10' for r in rows))
        self.assertIn(prep['reference_manifest_sha256'], (self.dest / 'summary.md').read_text())

    def test_existing_model_generates_only_missing_references_with_configured_count_seed(self):
        command = self.preparation_command()
        snapshot = v.artifact_snapshot('fixture_int8')
        shutil.rmtree(self.fixture.directory)
        self.fixture.directory.mkdir()  # Empty directories are also safe to prepare.
        self.args.mode = 'verify'
        self.args.prepare_vectors, self.args.prepare_seed = 5, 42
        status, report, _ = self.run_campaign(Port(packet(bytes([i, 2])) for i in range(5)), command)
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['reference-only', 'fpga-build', 'fpga-program'])
        self.assertEqual(snapshot, v.artifact_snapshot('fixture_int8'))
        prep = report['preparations'][0]
        self.assertEqual([prep[k] for k in ('training', 'extraction', 'references')], ['reused', 'reused', 'generated'])
        self.assertEqual(prep['vector_count'], 5)
        self.assertEqual(json.loads(self.fixture.manifest_path.read_text())['seed'], 42)

    def test_existing_onnx_extracts_only_missing_artifacts(self):
        command = self.preparation_command()
        original = self.fixture.onnx.read_bytes()
        shutil.rmtree(self.fixture.model_dir)
        shutil.rmtree(self.fixture.directory)
        self.args.mode = 'verify'
        status, report, _ = self.run_campaign(Port(packet(bytes([i, 2])) for i in range(10)), command)
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['extract', 'reference-only', 'fpga-build', 'fpga-program'])
        self.assertEqual(report['preparations'][0]['training'], 'reused')
        self.assertEqual(self.fixture.onnx.read_bytes(), original)

    def test_missing_parameter_is_extracted_without_retraining(self):
        command = self.preparation_command()
        self.fixture.weight.unlink()
        shutil.rmtree(self.fixture.directory)
        self.args.mode = 'verify'
        status, report, _ = self.run_campaign(Port(packet(bytes([i, 2])) for i in range(10)), command)
        self.assertEqual(status, 0)
        self.assertEqual(self.calls, ['extract', 'reference-only', 'fpga-build', 'fpga-program'])
        self.assertEqual(report['preparations'][0]['extraction'], 'generated')

    def test_invalid_or_incomplete_datasets_never_invoke_preparation_recipes(self):
        mutations = ('pair', 'node', 'marker', 'manifest', 'hash', 'identity')
        for mutation in mutations:
            with self.subTest(mutation=mutation):
                self.cohort(2)
                self.args.mode = 'sweep'
                self.args.parallelisms = [1, 2, 4]
                self.dest = self.root / f'build/invalid-{mutation}'
                self.dest.mkdir()
                if mutation == 'pair':
                    (self.fixture.directory / 'output_001.hex').unlink()
                elif mutation == 'node':
                    (self.fixture.directory / 'nodes/view/input_000.hex').unlink()
                elif mutation == 'marker':
                    (self.fixture.directory / '.reference-in-progress').touch()
                elif mutation == 'manifest':
                    self.fixture.manifest_path.unlink()
                elif mutation == 'hash':
                    (self.fixture.directory / 'input_000.hex').write_text('ff\n02\n')
                else:
                    self.fixture.manifest['onnx_sha256'] = '0' * 64
                    self.fixture.save()
                evidence = {p: p.read_bytes() for p in self.fixture.directory.rglob('*') if p.is_file()}
                status, report, serial = self.run_campaign()
                self.assertEqual(status, 1)
                self.assertEqual(self.calls, [])
                serial.assert_not_called()
                prep = report['preparations'][0]
                self.assertEqual(prep['references'], 'failed')
                self.assertEqual(prep['category'], 'invalid_reference_provenance')
                self.assertEqual(prep['vector_count'], 2)
                self.assertEqual({p: p.read_bytes() for p in self.fixture.directory.rglob('*') if p.is_file()}, evidence)
                shutil.rmtree(self.fixture.directory)

    def test_preparation_stage_failures_continue_to_next_model_and_preserve_reports(self):
        for target, category in (('train', 'training_export_failure'), ('extract', 'extraction_failure'),
                                 ('reference-only', 'reference_generation_failure')):
            with self.subTest(target=target):
                self.calls.clear()
                self.args.mode = 'sweep'
                self.args.models = ['missing', 'fixture']
                self.args.parallelisms = [1, 2, 4]
                self.dest = self.root / f'build/fail-{target}'
                self.dest.mkdir()
                def command(argv, log, timeout, cwd):
                    if 'MODEL=missing' in argv:
                        stage = argv[3]
                        self.calls.append(stage)
                        log.write_text('preparation failure evidence\n')
                        if stage == target:
                            return 7
                        if stage == 'train':
                            (self.fixture.artifacts / 'missing_int8.onnx').write_bytes(b'ONNX fixture')
                        else:
                            dest = self.fixture.artifacts / 'missing_int8'
                            dest.mkdir(exist_ok=True)
                            (dest / 'model.json').write_text(json.dumps(dict(self.fixture.model,
                                name='missing_int8', source='missing_int8.onnx')))
                            (dest / 'weight.hex').write_text('01\n')
                        return 0
                    return self.command(argv, log, timeout, cwd)
                status, report, _ = self.run_campaign(Port([packet(b'\x01\x02')] * 6), command)
                self.assertEqual(status, 1)
                self.assertEqual([c['result'] for c in report['configurations']], ['FAIL'] * 3 + ['PASS'] * 3)
                self.assertTrue(all(c['category'] == category for c in report['configurations'][:3]))
                self.assertTrue(all(c['stages'] == [] for c in report['configurations'][:3]))
                prep = report['preparations'][0]
                self.assertEqual(prep['status'], 'FAIL')
                self.assertEqual(prep['stages'][-1]['exit_code'], 7)
                self.assertIn('failure evidence', Path(prep['stages'][-1]['log']).read_text())
                self.assertEqual(json.loads((self.dest / 'summary.json').read_text())['status'], 'FAIL')
                self.assertEqual(self.calls.count(target), 1)
                self.assertEqual(self.calls.count('fpga-build'), 3)
                (self.fixture.artifacts / 'missing_int8.onnx').unlink(missing_ok=True)
                shutil.rmtree(self.fixture.artifacts / 'missing_int8', ignore_errors=True)

    def test_missing_onnx_with_existing_references_fails_without_training(self):
        self.args.mode = 'verify'
        self.fixture.onnx.unlink()
        original = self.fixture.manifest_path.read_bytes()
        status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(report['preparations'][0]['category'], 'missing_model_artifacts')
        self.assertEqual(self.calls, [])
        serial.assert_not_called()
        self.assertEqual(self.fixture.manifest_path.read_bytes(), original)

    def test_reference_change_during_build_prevents_programming(self):
        self.args.mode = 'verify'
        def command(argv, *args):
            result = self.command(argv, *args)
            if argv[3] == 'fpga-build':
                self.cohort(1)
            return result
        status, report, serial = self.run_campaign(command=command)
        self.assertEqual(status, 1)
        self.assertEqual(report['configurations'][0]['category'], 'invalid_reference_provenance')
        self.assertEqual(self.calls, ['fpga-build'])
        serial.assert_not_called()

    def test_invalid_existing_artifact_identity_without_references_fails_without_generation(self):
        self.args.mode = 'verify'
        shutil.rmtree(self.fixture.directory)
        self.fixture.model['source'] = 'another_model.onnx'
        self.fixture.metadata.write_text(json.dumps(self.fixture.model))
        status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        prep = report['preparations'][0]
        self.assertEqual(prep['category'], 'invalid_model_provenance')
        self.assertIn('another_model.onnx', prep['error'])
        self.assertEqual(self.calls, [])
        serial.assert_not_called()

    def test_interrupted_preparation_preserves_checkpoint_and_stage_log(self):
        self.args.mode = 'verify'
        shutil.rmtree(self.fixture.directory)
        def command(argv, log, *args):
            log.write_text('interrupted reference generation evidence')
            raise KeyboardInterrupt()
        status, report, serial = self.run_campaign(command=command)
        self.assertEqual(status, 1)
        self.assertEqual(report['status'], 'INTERRUPTED')
        prep = report['preparations'][0]
        self.assertEqual(prep['status'], 'INTERRUPTED')
        self.assertEqual(prep['references'], 'failed')
        self.assertEqual(prep['stages'][0]['status'], 'INTERRUPTED')
        self.assertIn('evidence', Path(prep['stages'][0]['log']).read_text())
        serial.assert_not_called()
        self.assertEqual(json.loads((self.dest / 'summary.json').read_text())['status'], 'INTERRUPTED')

    def test_changed_snapshot_is_rejected_instead_of_selecting_new_vectors(self):
        self.args.mode = 'sweep'
        self.args.parallelisms = [1, 2, 4]
        original = v.Campaign.uart_vectors
        def mutate(campaign, refs):
            original(campaign, refs)
            self.cohort(1)  # A newly generated, individually valid cohort.
        with patch.object(v.Campaign, 'uart_vectors', mutate), patch.object(v, 'discover', wraps=v.discover) as discover:
            status, report, serial = self.run_campaign()
        self.assertEqual(status, 1)
        self.assertEqual(discover.call_count, 1)
        self.assertEqual([c['result'] for c in report['configurations']], ['PASS', 'FAIL', 'FAIL'])
        self.assertTrue(all(c['discovered'] == 2 for c in report['configurations']))
        cohorts = [[(r['index'], r['input_sha256'], r['expected_sha256']) for r in c['vectors']]
                   for c in report['configurations']]
        self.assertEqual(cohorts[0], cohorts[1])
        self.assertEqual(cohorts[0], cohorts[2])
        self.assertEqual(self.calls, ['fpga-build', 'fpga-program'])
        serial.assert_called_once()

    def test_invalid_pairs_manifests_and_malformed_hashed_files_are_reported(self):
        for mutation in ('missing_input', 'missing_output', 'orphan_input', 'orphan_output',
                         'duplicate', 'malformed', 'length', 'zero_manifest', 'no_manifest', 'bad_json'):
            with self.subTest(mutation=mutation):
                self.cohort(2)
                self.dest = self.root / f'build/{mutation}'
                self.dest.mkdir()
                if mutation.startswith('missing_'):
                    (self.fixture.directory / f'{mutation[8:]}_001.hex').unlink()
                elif mutation.startswith('orphan_'):
                    (self.fixture.directory / f'{mutation[7:]}_002.hex').write_text('01\n02\n')
                elif mutation == 'duplicate':
                    (self.fixture.directory / 'input_0000.hex').write_text('01\n02\n')
                elif mutation in ('malformed', 'length'):
                    path = self.fixture.directory / 'input_001.hex'
                    path.write_text('GG\n02\n' if mutation == 'malformed' else '01\n')
                    self.fixture.manifest['vector_sha256'][path.name] = v.sha256(path)
                    self.fixture.save()
                elif mutation == 'zero_manifest':
                    self.fixture.manifest.update(tests=0, test_indices=[])
                    self.fixture.save()
                elif mutation == 'no_manifest':
                    self.fixture.manifest_path.unlink()
                else:
                    self.fixture.manifest_path.write_text('{"tests":2,"tests":2}')
                status, report, serial = self.run_campaign()
                config = report['configurations'][0]
                self.assertEqual(status, 1)
                self.assertEqual(config['result'], 'FAIL')
                self.assertEqual(config['discovered'], 3 if mutation.startswith('orphan') else 2)
                self.assertEqual(config['failed'], config['discovered'])
                self.assertTrue(config['error'])
                serial.assert_not_called()
                self.assertEqual(self.calls, [])

    def test_unsupported_and_serial_failure_are_explicit(self):
        self.args.parallelisms = [3]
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
    def test_verification_needs_no_count_and_preparation_count_is_separate(self):
        for mode in ('uart', 'verify', 'sweep'):
            args = v.arguments([mode, '--models', 'mnist'])
            self.assertFalse(hasattr(args, 'reference_vectors'))
            self.assertFalse(hasattr(args, 'seed'))
            self.assertEqual((args.prepare_vectors, args.prepare_seed), (10, 0))
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                v.arguments([mode, '--models', 'mnist', '--reference-vectors', '10'])
        args = v.arguments(['verify', '--models', 'mnist', '--prepare-vectors', '20', '--prepare-seed', '42'])
        self.assertEqual((args.prepare_vectors, args.prepare_seed), (20, 42))
        for count in ('0', '-1'):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                v.arguments(['verify', '--models', 'mnist', '--prepare-vectors', count])

    def test_only_ch340_is_autoselected_and_override_is_explicit(self):
        digilent = SimpleNamespace(device='jtag', vid=0x0403, pid=0x6010)
        ch340 = SimpleNamespace(device='uart', vid=0x1A86, pid=0x7523)
        self.assertEqual(v.select_port(ports=[digilent, ch340]), 'uart')
        self.assertEqual(v.select_port('explicit', []), 'explicit')
        for ports in ([], [digilent], [ch340, ch340]):
            with self.assertRaises(v.Failure):
                v.select_port(ports=ports)

    def test_unsupported_raw_configuration_fails_before_preparation(self):
        for arguments in (
            ['verify', '--models', 'gan', '--input-mode', 'raw-uint8'],
            ['verify', '--models', 'mnist', '--input-mode', 'raw-uint8',
             '--input-contract', 'mnist-totensor-f32-v1'],
            ['uart', '--models', 'mnist', '--input-mode', 'raw-uint8',
             '--input-contract', 'mnist-totensor-f32-v1', '--samples', 'samples'],
        ):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                v.arguments(arguments)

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
