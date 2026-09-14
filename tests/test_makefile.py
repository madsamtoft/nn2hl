import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


MAKE = shutil.which('make')
ROOT = Path(__file__).resolve().parents[1]
COMMAND_STUB = '''\
import json
import os
import sys
import time

arguments = sys.argv[1:]
module = arguments[1]

def record(event):
    with open(os.environ['MAKE_STUB_LOG'], 'a') as log:
        log.write(json.dumps({'event': event, 'args': arguments}) + '\\n')

record('start')
if module == 'training.train':
    time.sleep(0.15)
if module == os.environ.get('MAKE_STUB_FAIL_MODULE'):
    record('failed')
    sys.exit(3)
record('finish')
'''


@unittest.skipUnless(MAKE, 'GNU Make is required')
class MakefileTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        shutil.copy2(ROOT / 'Makefile', self.directory / 'Makefile')
        stub = self.directory / 'command_stub.py'
        stub.write_text(COMMAND_STUB)
        command = [sys.executable, str(stub)]
        self.python_command = (subprocess.list2cmdline(command) if os.name == 'nt'
                               else shlex.join(command))
        self.log_path = self.directory / 'commands.jsonl'

    def run_make(self, *arguments, fail_module=None):
        environment = os.environ.copy()
        environment['MAKE_STUB_LOG'] = str(self.log_path)
        environment.pop('MAKE_STUB_FAIL_MODULE', None)
        for name in ('MAKEFLAGS', 'MFLAGS', 'GNUMAKEFLAGS'):
            environment.pop(name, None)
        if fail_module:
            environment['MAKE_STUB_FAIL_MODULE'] = fail_module
        return subprocess.run(
            [MAKE, '--no-print-directory', f'PYTHON={self.python_command}', *arguments],
            cwd=self.directory, env=environment, text=True,
            capture_output=True, timeout=20,
        )

    def records(self):
        if not self.log_path.exists():
            return []
        return [json.loads(line) for line in self.log_path.read_text().splitlines()]

    def test_parallel_all_waits_for_training_and_forwards_settings(self):
        # Targets must run even when a file shares their name.
        for name in ('all', 'train', 'extract'):
            (self.directory / name).touch()
        result = self.run_make('-j4', 'all', 'MODEL=gan', 'DATASET=mnist',
                               'BATCH_SIZE=7', 'EPOCHS=2', 'LEARNING_RATE=0.005')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        records = self.records()
        self.assertEqual([(record['event'], record['args'][1]) for record in records], [
            ('start', 'training.train'), ('finish', 'training.train'),
            ('start', 'training.extract'), ('finish', 'training.extract'),
        ])
        self.assertEqual(records[0]['args'], [
            '-m', 'training.train', '--model', 'gan', '--dataset', 'mnist',
            '--batch-size', '7', '--epochs', '2', '--learning-rate', '0.005', '--qat',
        ])
        self.assertEqual(records[2]['args'], ['-m', 'training.extract', '--model', 'gan'])

    def test_all_propagates_failures_and_stops_after_failed_training(self):
        for module in ('training.train', 'training.extract'):
            with self.subTest(module=module):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make('-j4', 'all', fail_module=module)
                self.assertNotEqual(result.returncode, 0)
                records = self.records()
                expected_modules = ['training.train']
                if module == 'training.extract':
                    expected_modules.append('training.extract')
                self.assertEqual([record['args'][1] for record in records
                                  if record['event'] == 'start'], expected_modules)
                self.assertEqual(records[-1]['event'], 'failed')

    def test_all_rejects_non_qat_before_running_any_command(self):
        for value in ('0', '2', ''):
            with self.subTest(qat=value):
                result = self.run_make('-j4', 'all', f'QAT={value}')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('all requires QAT=1', result.stderr)
                self.assertEqual(self.records(), [])

    def test_standalone_training_and_cli_forwarding(self):
        cases = [
            (('train', 'QAT=0', 'MODEL=mlp'), [
                '-m', 'training.train', '--model', 'mlp', '--dataset', 'mnist',
                '--batch-size', '64', '--epochs', '5', '--learning-rate', '1e-3',
            ]),
            (('extract', 'MODEL=gan'), ['-m', 'training.extract', '--model', 'gan']),
            (('extract', 'MODEL=gan', 'ONNX_FILES=first.onnx second.onnx'),
             ['-m', 'training.extract', 'first.onnx', 'second.onnx']),
            (('inspect', 'MODEL=gan'), ['-m', 'training.inspect_onnx', '--model', 'gan']),
        ]
        for arguments, expected in cases:
            with self.subTest(arguments=arguments):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make(*arguments)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(self.records(), [
                    {'event': 'start', 'args': expected},
                    {'event': 'finish', 'args': expected},
                ])


if __name__ == '__main__':
    unittest.main()
