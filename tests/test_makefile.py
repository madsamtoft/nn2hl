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
if module in ('training.train', 'sbt'):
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
        for name in ('training/Makefile', 'extract/Makefile', 'vivado/Makefile',
                     'vivado/targets.mk', 'vivado/config.mk'):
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
        # Default-value assertions must not inherit a developer's training settings.
        # Tests of environment precedence opt in through environment_overrides.
        for name in ('MODEL', 'DATASET', 'BATCH_SIZE', 'EPOCHS', 'LEARNING_RATE',
                     'DEVICE', 'ONNX_FILES', 'DUALPORT'):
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
            '--batch-size', '7', '--epochs', '2', '--device', 'cpu',
            '--learning-rate', '0.005',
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
        for target in (('train',), ('-C', 'training', 'train'), ('-j4', 'train-onnx')):
            for device_override in ((), ('DEVICE=cpu',)):
                with self.subTest(target=target, device_override=device_override):
                    self.log_path.unlink(missing_ok=True)
                    result = self.run_make(*target, 'EPOCHS=2', *device_override,
                                           environment_overrides={
                                               'MODEL': 'mlp', 'EPOCHS': '9',
                                               'LEARNING_RATE': '0.02', 'DEVICE': 'cuda'})
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    arguments = self.records()[0]['args']
                    for option, value in [('--model', 'mlp'), ('--epochs', '2'),
                                          ('--learning-rate', '0.02'),
                                          ('--device', 'cpu' if device_override else 'cuda')]:
                        self.assertEqual(arguments[arguments.index(option) + 1], value)

    def test_help_does_not_run_python(self):
        for directory in ('.', 'training', 'extract'):
            result = self.run_make('-C', directory, 'help')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertTrue(result.stdout)
        self.assertEqual(self.records(), [])

    def test_mini_is_the_only_board_and_forwards_baud(self):
        result = self.run_make('-n', 'compile-model', 'FPGA_BAUD_RATE=57600')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('runMain top.ShengtengMiniTop simple_mnist_int8 1 100 57600 '
                      'generated/fpga/simple_mnist_int8/p1', result.stdout)
        self.assertIn('-m scripts.fpga_identity', result.stdout)
        for override in ('FPGA_PROFILE=legacy', 'FPGA_PROFILE=shengteng_pro', 'FPGA_TOP=FPGATop',
                         'FPGA_CLOCKING=0', 'CLOCK_OUTPUT_MHZ=125'):
            result = self.run_make('-n', 'compile-model', override)
            self.assertNotEqual(result.returncode, 0, override)

    def test_dualport_reaches_elaboration_tests_and_rtl_cache(self):
        for target in ('compile-model', 'fpga-project', 'test-model'):
            for value in ('false', 'true'):
                with self.subTest(target=target, value=value):
                    result = self.run_make('-n', target, 'PARALLELISM=4', f'DUALPORT={value}')
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    self.assertIn(f'-Dnn2hl.dualPortActivation={value}', result.stdout)
                    if target != 'test-model':
                        self.assertIn(f'--dualport {value}', result.stdout)
        result = self.run_make('-n', 'compile-model', 'PARALLELISM=4')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('-Dnn2hl.dualPortActivation=false', result.stdout)
        self.assertIn('--dualport false', result.stdout)

    def test_dualport_selects_separate_rtl_and_project_paths(self):
        for target in ('fpga-project', 'fpga-gui-only', 'fpga-project-check', 'fpga-program-only'):
            for value, suffix in (('false', ''), ('true', '-dual')):
                with self.subTest(target=target, value=value):
                    result = self.run_make('-n', target, 'QUANT_MODEL=mnist_int8',
                                           'PARALLELISM=8', f'DUALPORT={value}')
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    self.assertIn(f'vivado/build/mnist_int8/p8{suffix}/', result.stdout)
                    if target != 'fpga-program-only':
                        self.assertIn(f'generated/fpga/mnist_int8/p8{suffix}/', result.stdout)
        result = self.run_make('-n', 'fpga-project', 'PARALLELISM=8', 'DUALPORT=true',
                               'FPGA_RTL_DIR=generated/custom-rtl/', 'FPGA_BUILD_ROOT=build/custom-vivado')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('generated/custom-rtl/', result.stdout)
        self.assertIn('build/custom-vivado/board', result.stdout)
        self.assertNotIn('p8-dual/', result.stdout)

    def test_dualport_rejects_invalid_boolean_and_scalar_parallelism(self):
        for options, message in ((('DUALPORT=yes',), 'DUALPORT must be true or false'),
                                 (('DUALPORT=true', 'PARALLELISM=1'), 'PARALLELISM>=2')):
            with self.subTest(options=options):
                result = self.run_make('compile-model', *options)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(message, result.stderr)
                self.assertEqual(self.records(), [])

    def test_pipelining_propagates_and_isolates_generated_artifacts(self):
        for value in ('0', '1'):
            for p in (1, 4, 16, 32):
                result = self.run_make('-n', 'fpga-build', f'PIPELINING={value}', f'PARALLELISM={p}')
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn(f'-Dnn2hl.pipelining={value}', result.stdout)
                self.assertIn(f'--pipelining {value}', result.stdout)
                self.assertIn(f'PIPELINING="{value}"', result.stdout)
                suffix = '-pipeline' if value == '1' else ''
                self.assertIn(f'/p{p}{suffix}/', result.stdout)
        result = self.run_make('-n', 'test-model', 'PIPELINING=1')
        self.assertIn('-Dnn2hl.pipelining=1', result.stdout)
        result = self.run_make('-n', 'fpga-build', 'PIPELINING=2')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('PIPELINING must be 0 or 1', result.stderr)

    def test_raw_input_generation_selects_contract_and_identity(self):
        result = self.run_make('-n', 'compile-model', 'MODEL=mnist',
                               'FPGA_INPUT_MODE=raw-uint8', 'FPGA_INPUT_CONTRACT=mnist-totensor-f32-v1')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('raw-uint8 mnist-totensor-f32-v1', result.stdout)
        self.assertIn('--input-mode raw-uint8 --input-contract mnist-totensor-f32-v1', result.stdout)

    def test_p8_elaboration_and_board_outputs_use_the_same_parallelism(self):
        result = self.run_make('-n', 'fpga-project', 'QUANT_MODEL=simple_mnist_int8',
                               'PARALLELISM=8', 'FPGA_RUNTIME=wsl')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('runMain top.ShengtengMiniTop simple_mnist_int8 8 100 115200 '
                      'generated/fpga/simple_mnist_int8/p8/', result.stdout)
        self.assertIn('vivado/build/simple_mnist_int8/p8/', result.stdout)
        self.assertIn('vivado-wsl.sh', result.stdout)
        self.assertNotIn('CORE_XDC=""', result.stdout)
        result = self.run_make('-n', 'compile-model', 'FPGA_PART=other-part')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('requires an explicit FPGA_XDC_DIR', result.stderr)

    def test_physical_targets_select_runner_and_propagate_configuration(self):
        for target, mode in [('verify-uart', 'uart'), ('fpga-verify', 'verify'), ('fpga-sweep', 'sweep')]:
            result = self.run_make('-n', target, 'MODEL=gan', 'PARALLELISM=4', 'UART_PORT=fake',
                                   'MODELS=mnist gan', 'PARALLELISMS=1 4')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('-m scripts.fpga_verify ' + mode, result.stdout)
            self.assertIn('--port "fake"', result.stdout)
            self.assertNotIn('runMain', result.stdout)
            self.assertNotIn('--reference-vectors', result.stdout)
            self.assertNotIn('--seed', result.stdout)
            self.assertNotIn('--tests', result.stdout)
            if mode == 'sweep':
                self.assertIn('--models mnist gan', result.stdout)
                self.assertIn('--parallelisms 1 4', result.stdout)
            else:
                self.assertIn('--quant-model "gan_generator_int8"', result.stdout)

    def test_quantized_model_name_does_not_gain_a_second_suffix(self):
        result = self.run_make('-n', 'verify-uart', 'MODEL=mnist_int8')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('--quant-model "mnist_int8"', result.stdout)
        self.assertNotIn('mnist_int8_int8', result.stdout)

    def test_reference_preparation_only_never_trains(self):
        result = self.run_make('-n', 'reference', 'REFERENCE_PREPARE_ONLY=1')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('verification/generate_reference.py', result.stdout)
        self.assertNotIn('training.train', result.stdout)
        self.assertNotIn('training.extract', result.stdout)

    def test_reference_count_controls_generation_but_never_uart_selection(self):
        result = self.run_make('-n', 'reference-only', 'MODEL=mnist', 'TEST_VECTORS=17')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('--tests 17', result.stdout)
        for target in ('verify-uart', 'fpga-verify', 'fpga-sweep'):
            result = self.run_make('-n', target, 'MODEL=mnist', 'TEST_VECTORS=17', 'FPGA_REFERENCE_VECTORS=3')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn('--reference-vectors', result.stdout)
            self.assertNotIn('--tests', result.stdout)
            if target == 'verify-uart':
                self.assertNotIn('--prepare-vectors', result.stdout)
                self.assertNotIn('--prepare-seed', result.stdout)
            else:
                self.assertIn('--prepare-vectors 17', result.stdout)
                self.assertIn('--prepare-seed 0', result.stdout)

    def test_physical_preparation_defaults_and_seed_override(self):
        for target in ('fpga-verify', 'fpga-sweep'):
            result = self.run_make('-n', target)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('--prepare-vectors 10 --prepare-seed 0', result.stdout)
            result = self.run_make('-n', target, 'TEST_VECTORS=5', 'REFERENCE_SEED=42')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('--prepare-vectors 5 --prepare-seed 42', result.stdout)

    def test_physical_runner_inherits_selected_python_and_training_options(self):
        (self.directory / 'command_stub.py').write_text('''import json
import os
from pathlib import Path
keys = ('PYTHON', 'DATASET', 'BATCH_SIZE', 'EPOCHS', 'LEARNING_RATE', 'DEVICE', 'DUALPORT')
Path(os.environ['MAKE_STUB_LOG']).write_text(json.dumps({k: os.environ.get(k) for k in keys}) + '\\n')
''')
        for target in ('fpga-verify', 'fpga-sweep'):
            result = self.run_make(target, 'EPOCHS=2', 'BATCH_SIZE=7', 'LEARNING_RATE=0.005',
                                   'DATASET=mnist', 'DEVICE=cpu', 'PARALLELISM=4', 'DUALPORT=true')
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual(self.records(), [dict(PYTHON=self.python_command, DATASET='mnist',
                             BATCH_SIZE='7', EPOCHS='2', LEARNING_RATE='0.005', DEVICE='cpu', DUALPORT='true')])

    def vivado_stage_stub(self):
        (self.directory / 'vivado/Makefile').write_text('''include vivado/config.mk
.PHONY: project synth build gui check
project synth build gui check:
\t$(PYTHON) -m vivado_stage $@ --model "$(QUANT_MODEL)" --p "$(PARALLELISM)" --xpr "$(FPGA_PROJECT_FILE)"
''')

    def test_build_and_gui_run_once_in_dependency_order_under_parallel_make(self):
        self.vivado_stage_stub()
        for goals in (('fpga-build', 'fpga-gui'), ('-j4', 'fpga-build', 'fpga-gui'),
                      ('-j4', 'fpga-gui', 'fpga-build'), ('-j4', 'fpga-build', 'fpga-project-check')):
            with self.subTest(goals=goals):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make(*goals, 'MODEL=mnist', 'PARALLELISM=4')
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                records = self.records()
                check = [r for r in records if '--check' in r['args']]
                self.assertEqual(len(check), 2)  # one start and one finish, one RTL check
                stages = [r for r in records if r['args'][:2] == ['-m', 'vivado_stage']]
                last = 'check' if 'fpga-project-check' in goals else 'gui'
                self.assertEqual([(r['event'], r['args'][2]) for r in stages],
                                 [('start', 'build'), ('finish', 'build'), ('start', last), ('finish', last)])
                for record in stages:
                    self.assertIn('mnist_int8', record['args'])
                    self.assertIn('4', record['args'])
                    self.assertIn('vivado/build/mnist_int8/p4/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_mnist_int8.xpr', record['args'])

    def test_gui_project_creation_and_existing_only_have_distinct_dependencies(self):
        self.vivado_stage_stub()
        for target, expected in (('fpga-gui', ['project', 'gui']), ('fpga-gui-only', ['gui']),
                                 ('fpga-project-check', ['check'])):
            with self.subTest(target=target):
                self.log_path.unlink(missing_ok=True)
                result = self.run_make('-j4', target, 'MODEL=mnist', 'PARALLELISM=4')
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual([r['args'][2] for r in self.records()
                                  if r['event'] == 'start' and r['args'][:2] == ['-m', 'vivado_stage']], expected)

    def test_failed_build_cannot_launch_gui(self):
        self.vivado_stage_stub()
        result = self.run_make('-j4', 'fpga-build', 'fpga-gui', fail_module='vivado_stage')
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(any(r['args'][:3] == ['-m', 'vivado_stage', 'gui'] for r in self.records()))

    def test_successful_project_collects_messages_without_script_execute_permission(self):
        scripts = self.directory / 'vivado/scripts'
        scripts.mkdir()
        collector = scripts / 'collect_messages.sh'
        shutil.copy2(ROOT / 'vivado/scripts/collect_messages.sh', collector)
        collector.chmod(0o644)
        fake = self.directory / 'fake-vivado'
        fake.write_text('''#!/usr/bin/env python3
from pathlib import Path
import sys
Path(sys.argv[sys.argv.index('-log') + 1]).write_text('WARNING: simulated project warning\\n')
''')
        fake.chmod(0o755)
        result = self.run_make('-f', 'vivado/Makefile', 'project', 'FPGA_RUNTIME=native',
                               'FPGA_BUILD_ROOT=vivado/build/selected/p4', f'FPGA_VIVADO_LINUX={fake}')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        messages = self.directory / 'vivado/build/selected/p4/messages'
        self.assertEqual((messages / 'warnings').read_text(), 'WARNING: simulated project warning\n')
        self.assertEqual((messages / 'errors').read_text(), '')

    def test_vivado_failure_invalidates_acceptance_and_keeps_diagnostics(self):
        shutil.copy2(ROOT / 'vivado/Makefile', self.directory / 'vivado/Makefile')
        scripts = self.directory / 'vivado/scripts'
        scripts.mkdir()
        shutil.copy2(ROOT / 'vivado/scripts/collect_messages.sh', scripts / 'collect_messages.sh')
        fake = self.directory / 'fake-vivado'
        fake.write_text('''#!/usr/bin/env python3
from pathlib import Path
import sys
Path(sys.argv[sys.argv.index('-log') + 1]).write_text('ERROR: simulated Vivado execution failure\\n')
raise SystemExit(7)
''')
        fake.chmod(0o755)
        board = self.directory / 'vivado/build/selected/p4/board'
        board.mkdir(parents=True)
        (board / 'build-receipt.txt').write_text('old success')
        (board / 'nn_simple_mnist_int8.bit').write_text('old bitstream')
        result = self.run_make('-f', 'vivado/Makefile', 'build', 'FPGA_RUNTIME=native',
                               'FPGA_BUILD_ROOT=vivado/build/selected/p4', f'FPGA_VIVADO_LINUX={fake}')
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((board / 'build-receipt.txt').exists())
        self.assertFalse((board / 'nn_simple_mnist_int8.bit').exists())
        logs = list((board / 'logs').glob('build-*.log'))
        self.assertEqual(len(logs), 1)
        self.assertIn('simulated Vivado execution failure', logs[0].read_text())

    def test_gui_runtime_selection_uses_exact_project_and_native_windows_arguments(self):
        shutil.copy2(ROOT / 'vivado/Makefile', self.directory / 'vivado/Makefile')
        for settings, expected in ((('FPGA_RUNTIME=native', 'FPGA_VIVADO_LINUX=/tools/vivado'), '"/tools/vivado" -mode gui'),
                                   (('FPGA_RUNTIME=native', 'OS=Windows_NT'), 'MSYS2_ARG_CONV_EXCL'),
                                   (('FPGA_RUNTIME=docker',), 'GUI launching is unavailable')):
            with self.subTest(settings=settings):
                result = self.run_make('-n', 'fpga-gui-only', 'MODEL=mnist', 'PARALLELISM=4', *settings)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn(expected, result.stdout)
                self.assertIn('mnist_int8/p4/xc7a200tfbv484-2/ShengtengMiniTop/board/project/nn_mnist_int8.xpr', result.stdout)
                self.assertNotIn('find ', result.stdout)

    def test_vivado_stage_thread_limits_inherit_global_limit_and_allow_overrides(self):
        shutil.copy2(ROOT / 'vivado/Makefile', self.directory / 'vivado/Makefile')
        for settings, synth, impl in (((), '2', '2'),
                                     (('FPGA_SYNTH_THREADS=1', 'FPGA_IMPL_THREADS=4'), '1', '4')):
            with self.subTest(settings=settings):
                result = self.run_make('-n', '-f', 'vivado/Makefile', 'build',
                                       'FPGA_THREADS=2', *settings)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn('THREADS="2"', result.stdout)
                self.assertIn(f'SYNTH_THREADS="{synth}"', result.stdout)
                self.assertIn(f'IMPL_THREADS="{impl}"', result.stdout)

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

    def test_parallel_test_goals_use_serial_sbt_processes(self):
        result = self.run_make('-j4', 'test-model', 'test-nodes', 'test-operators',
                               f'SBT={self.python_command} sbt', 'PARALLELISM=4')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        expected = []
        for suite in ('top.ModelTopTest', 'generator.ModelReferenceTest', 'operators.*'):
            for event in ('start', 'finish'):
                expected.append((event, ['sbt', f'testOnly {suite}']))
        self.assertEqual([(r['event'], r['args']) for r in self.records()], expected)

    def test_standalone_training_and_cli_forwarding(self):
        cases = [
            (('train', 'MODEL=mlp'), [
                '-m', 'training.train', '--model', 'mlp', '--dataset', 'mnist',
                '--batch-size', '64', '--epochs', '5', '--device', 'cpu',
                '--learning-rate', '1e-3',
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
