import csv
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class VivadoSummaryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.board = self.root / 'build/net/p2-dual-pipeline/part/Top/board'
        self.reports = self.board / 'reports'
        self.reports.mkdir(parents=True)
        (self.board / 'logs').mkdir()
        self.log = self.board / 'logs/build-20260101.log'
        self.util = ('| Slice LUTs* | 20 | 0 | 100 | 20.00 |\n'
                     '| Register as Flip Flop | 9 | 0 | 100 | 9.00 |\n'
                     '| Block RAM Tile | 1.5 | 0 | 100 | 1.50 |\n'
                     '| DSPs | 2 | 0 | 100 | 2.00 |\n')
        (self.reports / 'route_utilization.rpt').write_text(self.util)
        (self.reports / 'route_timing.rpt').write_text(
            'WNS(ns) TNS(ns) endpoints total WHS(ns)\n---- ---- ---- ---- ----\n1.2 0 0 10 0.1\n')

    def summarize(self, *args):
        output = self.root / 'out.md'
        process = subprocess.run([sys.executable, '-B', 'logs/vivado_summarize.py',
                                  *(args or [self.root / 'build']), '--markdown', output],
                                 check=True, capture_output=True, text=True)
        row, = csv.DictReader(io.StringIO(process.stdout))
        return row, output.read_text()

    def save_pipeline(self, rtl):
        rtl.mkdir(parents=True)
        plan = dict(version=32, enabled=True, lanes=2, banks=1, additional_read_latency=2,
                    additional_write_latency=1, structures={'bank-eligibility': dict(
                        kind='selection', levels=[2, 1])}, read_schedule=dict(preparation_depth=0))
        data = json.dumps(dict(model='net', parallelism=2, top='Top', memory_pipeline=plan)).encode()
        (rtl / 'identity.json').write_bytes(data)
        receipt = dict(model='net', parallelism=2, part='part', top='Top', pipelining=1,
                       timing='PASS', implementation='PASS', rtl_identity_sha256=hashlib.sha256(data).hexdigest())
        (self.board / 'build-receipt.txt').write_text(''.join(f'{k}={v}\n' for k, v in receipt.items()))

    def test_isolated_run_uses_hash_bound_plan_and_routed_tns(self):
        self.save_pipeline(self.root / 'rtl')
        (self.root / 'vivado').mkdir()
        self.board.rename(self.root / 'vivado/board')
        row, text = self.summarize('--runs', self.root)
        self.assertEqual((row['status'], row['dualport'], row['pipeline_version'], row['tns']),
                         ('PASS', '1', '32', '0'))
        self.assertEqual((row['additional_read_latency'], row['additional_write_latency']), ('2', '1'))
        self.assertEqual(json.loads(row['pipeline_structures'])['bank-eligibility']['levels'], [2, 1])
        self.assertIn('bank-eligibility (selection) 2 → 1', text)
        (self.root / 'rtl/identity.json').write_text('{}')
        with self.assertRaises(subprocess.CalledProcessError):
            self.summarize('--runs', self.root)

    def test_sweep_omits_pipeline_if_rtl_has_been_replaced(self):
        rtl = self.root / 'rtl/net/p2-dual-pipeline'
        self.save_pipeline(rtl)
        args = (self.root / 'build', '--rtl-root', self.root / 'rtl')
        row, _ = self.summarize(*args)
        self.assertEqual(row['pipeline_version'], '32')
        (rtl / 'identity.json').write_text('{}')
        row, _ = self.summarize(*args)
        self.assertEqual((row['status'], row['pipeline_version']), ('PASS', ''))

    def test_synthesis_error_excludes_old_route(self):
        self.log.write_text('ERROR: [Synth 8-6058] assertion failed | net\nERROR: wait_on_runs failed\n')
        row, text = self.summarize()
        self.assertIn('P=2, DUALPORT=1, PIPELINING=1', text)
        self.assertIn(r'assertion failed \| net', text)
        self.assertNotIn('wait_on_runs', text)
        self.assertEqual((row['status'], row['LUTs'], row['wns']), ('Synth failed', '', ''))

    def test_implementation_error_preserves_synthesis_estimates(self):
        (self.reports / 'synth_utilization.rpt').write_text(self.util)
        self.log.write_text('ERROR: [DRC UTLZ-1] RAMB over-utilized (This design requires 12 of such cell types but only 10 compatible sites)\n')
        row, text = self.summarize()
        self.assertIn('12 required, 10 available', text)
        self.assertEqual((row['stage'], row['LUTs'], row['BRAM'], row['whs']), ('synth', '20', '1.5', ''))

    def test_verification_requires_matching_reports(self):
        receipt = dict(model='net', parallelism='2', pipelining='1', part='part', top='Top',
                       timing='PASS', implementation='PASS', clock_output_mhz='100', bitstream_sha256='abc')
        (self.board / 'build-receipt.txt').write_text(''.join(f'{k}={v}\n' for k, v in receipt.items()))
        result = self.root / 'logs/fpga_test_sweep_01/run/net/p2/result.json'
        result.parent.mkdir(parents=True)
        hashes = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in self.reports.iterdir()}
        result.write_text(json.dumps(dict(build_receipt=receipt, quantized_model='net', parallelism=2,
                                          dualport=True, pipelining=True, bitstream_sha256='abc',
                                          routed_report_sha256=hashes, result='PASS', passed=1,
                                          numerical_mismatches=[], vectors=[dict(actual_model_execution_cycles=45)])))
        row, _ = self.summarize()
        self.assertEqual((row['latency_ms'], row['wns'], row['whs']), ('0.00045', '1.2', '0.1'))
        (self.reports / 'route_utilization.rpt').write_text(self.util + '\n')
        row, _ = self.summarize()
        self.assertEqual((row['verification'], row['fpga_cycles']), ('Report mismatch', ''))

    def test_timing_failure_keeps_routed_data(self):
        self.log.write_text('Timing failed. See reports/route_timing.rpt.\nERROR: wait_on_runs failed\n')
        row, _ = self.summarize()
        self.assertEqual((row['status'], row['stage'], row['whs']), ('Timing failed', 'route', '0.1'))

    def test_synth_only_and_interrupted_build(self):
        (self.reports / 'synth_utilization.rpt').write_text(self.util)
        (self.board / 'logs/synth-20260102.log').write_text('Synthesis completed\n')
        row, _ = self.summarize()
        self.assertEqual((row['status'], row['stage'], row['wns']), ('Synth only', 'synth', ''))
        (self.board / 'logs/build-20260103.log').write_text('Starting build\n')
        row, _ = self.summarize()
        self.assertEqual(row['status'], 'Incomplete')
