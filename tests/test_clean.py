"""Destructive cleanup checks run only in disposable Git worktrees."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from scripts import clean

ROOT = Path(__file__).resolve().parents[1]


class CleanTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='nn2hl-clean-')
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.root = self.base / 'repo'
        self.root.mkdir()
        for name in ('Makefile', 'config.mk', '.gitignore', 'vivado/.gitignore',
                     'scripts/clean.py', 'scripts/fpga_identity.py',
                     'vivado/Makefile', 'vivado/config.mk', 'vivado/targets.mk',
                     'vivado/clocking/async_io.tcl', 'vivado/constraints/artix7_200t_mini.xdc',
                     'vivado/rtl/README.md', 'src/main/resources/ParameterMemory.v'):
            destination = self.root / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / name, destination)
        for name in ('README.md', 'training/models/model.py', 'extract/source.py',
                     'project/build.properties', 'project/plugins.sbt',
                     'tests/fixtures/model.onnx', 'tests/fixtures/weights.hex',
                     'tests/fixtures/checkpoint.pt', 'tests/fixtures/source.sv',
                     'src/test/resources/models/permanent/weights.hex',
                     'verification/vectors/fixture/input_000.hex',
                     'artifacts/fixture/model.json', 'vivado/rtl/custom.sv'):
            self.write(name, b'permanent fixture\n')
        self.git('init', '-q')
        self.git('add', '-f', '.')
        self.permanent = self.snapshot()
        # Intentionally untracked inputs, tools, configuration and documentation.
        for name in ('data/MNIST/raw/images', '.venv/bin/python',
                     '.venv/lib/__pycache__/installed.pyc', 'vivado/local.mk',
                     'tools/custom-python/pyvenv.cfg', 'tools/custom-python/lib/__pycache__/installed.pyc',
                     'artifacts/README.md', 'artifacts/.gitkeep',
                     'build/README.md', 'generated/README.md',
                     'verification/vectors/README.md', 'vivado/build/README.md',
                     'vivado/build/docs/README.txt', 'notes/private.txt'):
            self.write(name, b'keep input/documentation\n' if name != 'vivado/local.mk' else
                       b'FPGA_PROFILE=obsolete\n')
        self.preserved = self.snapshot()

    def write(self, relative, data=b'generated\n'):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return path

    def git(self, *args):
        return subprocess.run(['git', '-C', str(self.root), *args], check=True, capture_output=True)

    def snapshot(self):
        return {p.relative_to(self.root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in self.root.rglob('*') if p.is_file() and '.git' not in p.relative_to(self.root).parts}

    def run_make(self, *args):
        env = {k: v for k, v in os.environ.items()
               if k not in ('MAKEFLAGS', 'MFLAGS', 'GNUMAKEFLAGS', 'MAKEOVERRIDES')}
        # The training Python, sbt and Vivado must never run for root clean.
        return subprocess.run(['make', '--no-print-directory', *args, 'PYTHON=/missing/training-python',
                               'SBT=/missing/sbt', 'FPGA_VIVADO_LINUX=/missing/vivado'],
                              cwd=self.root, env=env, capture_output=True, text=True, timeout=30)

    def populate(self):
        names = []
        for model in ('mnist_int8', 'simple_mnist_int8', 'gan_generator_int8'):
            names += [f'artifacts/{model}.onnx', f'artifacts/{model}_qat.pt',
                      f'artifacts/{model}/model.json', f'artifacts/{model}/fc3_weight.hex',
                      f'artifacts/{model}/fc3_bias.hex', f'artifacts/{model}/operators.txt',
                      f'artifacts/{model}/quantization.json', f'artifacts/{model}/.extract.tmp',
                      f'verification/vectors/{model}/reference.json',
                      f'verification/vectors/{model}/nodes/fc3/output_000.hex',
                      f'verification/vectors/{model}/input_000.hex',
                      f'verification/vectors/{model}/.reference-in-progress',
                      f'verification/vectors/onnx/{model}/reference.json',
                      f'src/test/resources/models/{model}/model.json']
            for p in (1, 2, 4):
                names += [f'generated/fpga/{model}/p{p}/{name}' for name in
                          ('ShengtengMiniTop.sv', 'identity.json', 'elaboration.json', 'clock-output-hz.txt')]
                names += [f'vivado/build/{model}/p{p}/board/{name}' for name in (
                    f'project/nn_{model}.xpr', f'project/nn_{model}.runs/synth_1/runme.log',
                    f'project/nn_{model}.runs/impl_1/routed.dcp', f'nn_{model}.bit',
                    'build-receipt.txt', 'clock-ip/clock.xci', '.Xil/cache', 'reports/timing.rpt')]
                names += [f'build/fpga-verification/old/{model}/p{p}/{name}' for name in (
                    'rtl/ShengtengMiniTop.sv', 'rtl/identity.json', 'vivado/board/old.bit',
                    'vivado/board/project/old.xpr', 'result.json', 'uart/tx.bin', 'stage.log')]
            # Earlier non-project/OOC flow and model-independent outputs.
            names += [f'vivado/build/{model}/ooc/post_synth.dcp']
        names += ['artifacts/gan_checkpoint.pt', 'artifacts/gan_exports.json',
                  'artifacts/gan_exports.json.tmp', 'artifacts/old.pth',
                  'generated/parameters/linear/int8_hash.hex', 'generated/parameters/conv/int8_hash.hex',
                  'target/scala-2.13/classes/Model.class', 'target/test-reports/results.xml',
                  'project/target/config-classes/cache', 'project/project/target/cache',
                  'test_run_dir/test/obj_dir/simulator', 'test_run_dir/test/wave.vcd',
                  'build/test-memory/linear.hex', 'build/conv-channel-address/parameter.hex',
                  'build/ci-fixtures/debug.onnx', 'build/ci-results/counts.json',
                  'build/ci-fixtures.tar.gz', 'build/onnx-comparison.txt',
                  'build/fpga-verification.lock/owner.json',
                  'build/fpga-verification/old/summary.json', 'build/fpga-verification/old/summary.md',
                  'build/fpga-verification/old/results.csv', 'build/custom-campaign/summary.json',
                  'vivado/build/old-profile/clock-sim/xsim.log', 'vivado/messages/errors.txt',
                  '.Xil/cache', 'vivado/.Xil/cache', 'vivado/scripts/.Xil/cache',
                  '.bsp/sbt.json', '.bloop/cache', '.metals/cache',
                  'training/__pycache__/train.pyc', 'verification/reference/__pycache__/io.pyc',
                  'extract/old.pyc', 'scripts/__pycache__/fpga_identity.pyc',
                  'ci/__pycache__/generate_models.pyc', 'tests/__pycache__/test.pyc',
                  '.pytest_cache/v/cache', '.mypy_cache/cache', '.ruff_cache/cache',
                  'clockInfo.txt', 'tight_setup_hold_pins.txt', 'vivado.jou', 'vivado.log',
                  'vivado_123.backup.jou', 'vivado/vivado_pid42.str', 'hs_err_pid123.log']
        for name in names:
            self.write(name)
        return names

    def assert_preserved(self):
        current = self.snapshot()
        for name, digest in self.preserved.items():
            self.assertEqual(current.get(name), digest, name)

    def test_complete_parallel_reset_and_idempotence(self):
        names = self.populate()
        result = self.run_make('-j4', 'clean', 'MODEL=bogus', 'QUANT_MODEL=', 'PARALLELISM=garbage')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        for name in names:
            self.assertFalse((self.root / name).exists(), name)
        self.assert_preserved()
        for path in ('target', 'project/target', 'project/project', 'test_run_dir',
                     'build/fpga-verification', 'vivado/messages', '.Xil', '.bsp',
                     'artifacts/gan_generator_int8', 'generated/fpga'):
            self.assertFalse((self.root / path).exists(), path)
        self.assertEqual(self.run_make('-j4', 'clean', 'clean-all', 'DATA_DIR=/').returncode, 0)
        self.assertFalse((self.root / 'data').exists())
        self.assertEqual(self.run_make('clean').returncode, 0)

    def test_nested_git_history_is_preserved(self):
        self.write('build/nested/.git/objects/keep', b'history')
        self.write('build/nested/generated.log')
        result = self.run_make('clean')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.root / 'build/nested/.git/objects/keep').read_bytes(), b'history')
        self.assertFalse((self.root / 'build/nested/generated.log').exists())

    def test_alternate_git_index_cannot_hide_tracked_fixtures(self):
        self.write('artifacts/old.pt')
        with patch.dict(os.environ, {'GIT_INDEX_FILE':str(self.base / 'unrelated-index')}):
            result = self.run_make('clean')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertFalse((self.root / 'artifacts/old.pt').exists())
        self.assert_preserved()

    def test_path_overrides_cannot_redirect_deletion(self):
        outside = self.base / 'outside'
        outside.mkdir()
        sentinel = outside / 'sentinel'
        sentinel.write_text('unrelated')
        for value in ('', '/', '..', str(outside), '$(shell false)',
                      '$(shell touch override-expanded)'):
            self.write('artifacts/old/model.json')
            args = [f'{name}={value}' for name in ('ARTIFACTS', 'BUILD_DIRS', 'TEST_MODELS_DIR',
                    'TEST_RUN_DIR', 'VERIFICATION_DIR', 'FPGA_BUILD_ROOT', 'FPGA_RTL_DIR', 'VIVADO_DIR')]
            result = self.run_make('clean', *args)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertFalse((self.root / 'artifacts/old').exists())
            self.assertEqual(sentinel.read_text(), 'unrelated')
            self.assertFalse((self.root / 'override-expanded').exists())
        self.assert_preserved()

    def test_symlinks_never_delete_their_targets(self):
        outside = self.base / 'outside'
        outside.mkdir()
        (outside / 'source.sv').write_text('source')
        (self.root / 'generated').mkdir(exist_ok=True)
        (self.root / 'generated/external').symlink_to(outside, target_is_directory=True)
        (self.root / 'generated/internal').symlink_to(self.root / 'training', target_is_directory=True)
        (self.root / 'target').symlink_to(outside, target_is_directory=True)
        (self.root / 'test_run_dir').symlink_to(self.base / 'missing', target_is_directory=True)
        (self.root / 'training/__pycache__').symlink_to(outside, target_is_directory=True)
        (self.root / 'artifacts/README.md').unlink()
        (self.root / 'artifacts/README.md').symlink_to(outside / 'source.sv')
        result = self.run_make('clean')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual((outside / 'source.sv').read_text(), 'source')
        self.assertFalse(os.path.lexists(self.root / 'target'))
        self.assertFalse(os.path.lexists(self.root / 'test_run_dir'))
        self.assertTrue((self.root / 'artifacts/README.md').is_symlink())
        self.assertTrue((self.root / 'training/models/model.py').is_file())

    def test_symlink_parent_fails_preflight_before_any_deletion(self):
        self.write('artifacts/generated.pt')
        shutil.rmtree(self.root / 'verification')
        outside = self.base / 'external-verification/vectors'
        outside.mkdir(parents=True)
        (outside / 'keep.hex').write_text('keep')
        (self.root / 'verification').symlink_to(outside.parent, target_is_directory=True)
        result = self.run_make('clean')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('symlink parent', result.stderr)
        self.assertTrue((self.root / 'artifacts/generated.pt').exists())
        self.assertEqual((outside / 'keep.hex').read_text(), 'keep')

    def test_dry_run_and_preview_do_not_delete(self):
        self.populate()
        before = self.snapshot()
        result = self.run_make('-n', 'clean')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('ALL models/references', result.stdout)
        self.assertIn('python3 -B scripts/clean.py', result.stdout)
        self.assertNotIn('vivado/Makefile', result.stdout)
        result = subprocess.run([sys.executable, '-B', 'scripts/clean.py', '--preview'],
                                cwd=self.root, capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Would remove: artifacts', result.stdout)
        self.assertEqual(self.snapshot(), before)

    def test_ignore_rules_cover_outputs_without_hiding_sources_or_readmes(self):
        ignored = ('artifacts/gan_generator_int8.onnx', 'artifacts/gan_generator_int8/fc3_weight.hex',
                   'generated/fpga/gan_generator_int8/p1/ShengtengMiniTop.sv',
                   'verification/vectors/mnist_int8/reference.json',
                   'vivado/build/gan_generator_int8/p4/board/project/nn_gan.xpr',
                   'build/fpga-verification/new/summary.md', 'vivado/messages/errors.txt',
                   'vivado/vivado_pid123.str', '.Xil/cache', '.ruff_cache/cache')
        visible = ('vivado/rtl/custom.sv', 'src/main/resources/ParameterMemory.v',
                   'vivado/clocking/async_io.tcl', 'tests/fixtures/weights.hex',
                   'artifacts/README.md', 'vivado/build/README.md', 'build/README.md',
                   'generated/README.md', 'verification/vectors/README.md')
        for expected, names in ((0, ignored), (1, visible)):
            for name in names:
                result = subprocess.run(['git', '-C', str(self.root), 'check-ignore', '--no-index', '-q', name])
                self.assertEqual(result.returncode, expected, name)

    def test_mixed_clean_and_build_goals_are_rejected(self):
        self.write('artifacts/keep-until-reset.pt')
        result = self.run_make('-j4', 'clean', 'fpga-build')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('separately', result.stderr)
        self.assertTrue((self.root / 'artifacts/keep-until-reset.pt').exists())

    def test_missing_outputs_and_git_metadata_errors(self):
        self.assertEqual(self.run_make('clean').returncode, 0)
        self.assertEqual(self.run_make('clean').returncode, 0)
        self.write('artifacts/old.pt')
        shutil.rmtree(self.root / '.git')
        self.assertNotEqual(self.run_make('clean').returncode, 0)
        self.assertTrue((self.root / 'artifacts/old.pt').exists())

    def test_deletion_errors_propagate(self):
        self.write('artifacts/old.pt')
        with patch.object(clean.os, 'unlink', side_effect=PermissionError('denied')):
            with self.assertRaisesRegex(PermissionError, 'denied'):
                clean.clean(self.root)

    def test_scoped_fpga_cleanup_preserves_other_state_and_rejects_unsafe_paths(self):
        selected = 'vivado/build/gan_generator_int8/p1'
        self.write(f'{selected}/.nn2hl-generated')
        self.write(f'{selected}/board/project/nn_gan.xpr')
        self.write('vivado/build/gan_generator_int8/p4/board/keep.bit')
        self.write('artifacts/gan_generator_int8/model.json')
        self.write('build/fpga-verification/keep/summary.json')
        clean.clean_fpga(self.root, selected)
        clean.clean_fpga(self.root, selected)
        self.assertFalse((self.root / selected).exists())
        self.assertTrue((self.root / 'vivado/build/gan_generator_int8/p4/board/keep.bit').exists())
        self.assertTrue((self.root / 'artifacts/gan_generator_int8/model.json').exists())
        self.assertTrue((self.root / 'build/fpga-verification/keep/summary.json').exists())
        for path in ('', '.', '..', '/', 'build', 'vivado/build', 'build/../training',
                     'artifacts', str(self.base / 'outside'), 'vivado/build/gan_generator_int8/p4'):
            with self.subTest(path=path), self.assertRaises(ValueError):
                clean.clean_fpga(self.root, path)
        (self.root / 'vivado/build/link').symlink_to(self.root / 'training', target_is_directory=True)
        with self.assertRaisesRegex(ValueError, 'symlink'):
            clean.clean_fpga(self.root, 'vivado/build/link')
        self.assert_preserved()
