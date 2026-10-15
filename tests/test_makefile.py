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
module = arguments[1] if arguments[0] == '-m' else arguments[0]

def record(event):
    with open(os.environ['MAKE_STUB_LOG'], 'a') as log:
        log.write(json.dumps({'event': event, 'args': arguments, 'cwd': os.getcwd()}) + '\\n')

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
        shutil.copy2(ROOT / 'config.mk', self.directory / 'config.mk')
        for name in ('training', 'extract', 'vivado'):
            (self.directory / name).mkdir()
        for name in ('training/Makefile', 'extract/Makefile', 'vivado/targets.mk'):
            shutil.copy2(ROOT / name, self.directory / name)
        stub = self.directory / 'command_stub.py'
        stub.write_text(COMMAND_STUB)
        command = [sys.executable, str(stub)]
        self.python_command = (subprocess.list2cmdline(command) if os.name == 'nt'
                               else shlex.join(command))
        self.log_path = self.directory / 'commands.jsonl'

    def run_make(self, *arguments, fail_module=None, environment_overrides=None):
        environment = os.environ.copy()
        environment['MAKE_STUB_LOG'] = str(self.log_path)
        environment.pop('MAKE_STUB_FAIL_MODULE', None)
        for name in ('MAKEFLAGS', 'MFLAGS', 'GNUMAKEFLAGS'):
            environment.pop(name, None)
        environment.update(environment_overrides or {})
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

    def test_parallel_preparation_waits_for_training_and_forwards_settings(self):
        # Targets must run even when a file shares their name.
        for name in ('train-onnx', 'train'):
            (self.directory / name).touch()
        result = self.run_make('-j4', 'train-onnx', 'MODEL=gan', 'DATASET=mnist',
                               'BATCH_SIZE=7', 'EPOCHS=2', 'LEARNING_RATE=0.005')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        records = self.records()
        self.assertEqual([(record['event'], record['args'][1]) for record in records], [
            ('start', 'training.train'), ('finish', 'training.train'),
            ('start', 'training.extract'), ('finish', 'training.extract'),
        ])
        self.assertEqual(records[0]['args'], [
            '-m', 'training.train', '--model', 'gan', '--dataset', 'mnist',
            '--batch-size', '7', '--epochs', '2', '--learning-rate', '0.005',
        ])
        self.assertEqual(records[2]['args'], ['-m', 'training.extract', '--model', 'gan'])

    def test_preparation_propagates_failures_and_stops_after_failed_training(self):
        for module in ('training.train', 'training.extract'):
            with self.subTest(module=module):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make('-j4', 'train-onnx', fail_module=module)
                self.assertNotEqual(result.returncode, 0)
                records = self.records()
                expected_modules = ['training.train']
                if module == 'training.extract':
                    expected_modules.append('training.extract')
                self.assertEqual([record['args'][1] for record in records
                                  if record['event'] == 'start'], expected_modules)
                self.assertEqual(records[-1]['event'], 'failed')

    def test_subdirectory_defaults_and_root_relative_python(self):
        # Relative interpreters must work after make -C changes directory.
        command = [sys.executable, 'command_stub.py']
        relative_python = (subprocess.list2cmdline(command) if os.name == 'nt'
                           else shlex.join(command))
        for directory, module in [('training', 'training.train'),
                                  ('extract', 'training.extract')]:
            with self.subTest(directory=directory):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make('-C', directory, f'PYTHON={relative_python}',
                                       'MODEL=gan')
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                records = self.records()
                self.assertEqual(len(records), 2)
                self.assertEqual(records[0]['args'][1], module)
                self.assertEqual(records[0]['cwd'], str(self.directory.resolve()))

    def test_environment_defaults_and_command_line_precedence(self):
        result = self.run_make('train', 'EPOCHS=2', environment_overrides={
            'MODEL': 'mlp', 'EPOCHS': '9', 'LEARNING_RATE': '0.02'})
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        arguments = self.records()[0]['args']
        for option, value in [('--model', 'mlp'), ('--epochs', '2'),
                              ('--learning-rate', '0.02')]:
            self.assertEqual(arguments[arguments.index(option) + 1], value)

    def test_help_does_not_run_python(self):
        for directory in ('.', 'training', 'extract'):
            result = self.run_make('-C', directory, 'help')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertTrue(result.stdout)
        self.assertEqual(self.records(), [])

    def test_dependency_installation_is_explicit(self):
        result = self.run_make('ensure-dependencies')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.records()[0]['args'],
                         ['-m', 'pip', 'install', '-r', 'training/requirements.txt'])

    def test_verification_only_does_not_train_or_extract(self):
        for source in ('integer', 'onnx'):
            result = self.run_make('-n', 'reference-only', 'test-model', 'test-nodes',
                                   f'REFERENCE_SOURCE={source}', 'REFERENCE_SEED=42')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn(f'--reference-source {source}', result.stdout)
            self.assertIn('--seed 42', result.stdout)
            self.assertEqual(result.stdout.count(f'-DreferenceSource={source}'), 2)
            self.assertNotIn('training.train', result.stdout)
            self.assertNotIn('training.extract', result.stdout)
            self.assertNotIn('pip install', result.stdout)
        self.assertEqual(self.records(), [])

    def test_standalone_training_and_cli_forwarding(self):
        cases = [
            (('train', 'MODEL=mlp'), [
                '-m', 'training.train', '--model', 'mlp', '--dataset', 'mnist',
                '--batch-size', '64', '--epochs', '5', '--learning-rate', '1e-3',
            ]),
            (('extract', 'MODEL=gan'), ['-m', 'training.extract', '--model', 'gan']),
            (('extract', 'MODEL=gan', 'ONNX_FILES=first.onnx second.onnx'),
             ['-m', 'training.extract', 'first.onnx', 'second.onnx']),
            (('inspect', 'MODEL=gan'), ['-m', 'training.inspect_onnx', '--model', 'gan']),
            (('-C', 'extract', 'inspect', 'MODEL=mlp'),
             ['-m', 'training.inspect_onnx', '--model', 'mlp']),
            (('-C', 'extract', 'ONNX_FILES=first.onnx second.onnx'),
             ['-m', 'training.extract', 'first.onnx', 'second.onnx']),
        ]
        for arguments, expected in cases:
            with self.subTest(arguments=arguments):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make(*arguments)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(self.records(), [
                    {'event': 'start', 'args': expected, 'cwd': str(self.directory.resolve())},
                    {'event': 'finish', 'args': expected, 'cwd': str(self.directory.resolve())},
                ])


if __name__ == '__main__':
    unittest.main()
