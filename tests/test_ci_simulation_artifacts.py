import contextlib
import fcntl
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from ci.run_scala import main as run_scala
from ci.simulation_artifacts import cleanup, complete_failed_run, complete_suite, complete_test, report, require_empty_outputs, snapshot


class SimulationArtifactsTest(unittest.TestCase):
    def setUp(self):
        tmp = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(contextlib.chdir(tmp))

    def write(self, path, text="evidence"):
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return path

    def suite_report(self, content='<testsuite name="a.Spec" tests="1"><testcase/></testsuite>'):
        return self.write('target/test-reports/TEST-a.Spec.xml', content)

    def test_success_archives_report_and_cleans_only_simulation_outputs(self):
        self.suite_report()
        self.write('test_run_dir/nested/custom/verilated/VModel__pch.h.fast.gch')
        self.write('test_run_dir/nested/custom/wave.vcd')
        self.write('build/simulator-regression/verilated/VBackendProbe')
        preserved = [self.write(path) for path in (
            'target/scala-2.13/classes/cache', 'artifacts/model/model.json',
            'verification/vectors/model/reference.json', 'build/another-investigation/log.txt')]
        destination = Path('build/ci-results/group')
        with contextlib.redirect_stdout(io.StringIO()):
            complete_suite('a.Spec', destination)
        self.assertTrue((destination / 'reports/TEST-a.Spec.xml').is_file())
        self.assertFalse(Path('test_run_dir').exists())
        self.assertFalse(Path('build/simulator-regression').exists())
        self.assertTrue(all(path.read_text() == 'evidence' for path in preserved))
        measurements = [json.loads(line) for line in (destination / 'disk-usage.jsonl').read_text().splitlines()]
        self.assertGreater(measurements[0]['simulation_bytes'], 0)
        self.assertEqual(measurements[1]['simulation_bytes'], 0)
        cleanup()  # Idempotent after retirement.

    def test_fixture_success_releases_only_its_target_and_records_pre_cleanup_peak(self):
        directory = Path('test_run_dir/passed')
        self.write(directory / 'verilated/model.gch')
        self.write(directory / 'Model.fir')
        peer = self.write('test_run_dir/active/Model.fir')
        destination = Path('build/ci-results/group')
        complete_test(directory, destination, 'passed')
        self.assertFalse(directory.exists())
        self.assertTrue(peer.is_file())
        measurements = [json.loads(line) for line in (destination / 'disk-usage.jsonl').read_text().splitlines()]
        self.assertGreater(measurements[0]['simulation_bytes'], measurements[1]['simulation_bytes'])
        self.assertIn('passed before cleanup', measurements[0]['label'])

    def test_fixture_failure_releases_bulk_but_retains_reproduction_and_diagnostics(self):
        directory = Path('test_run_dir/failed')
        bulk = [self.write(directory / ('verilated/model' + suffix))
                for suffix in ('.gch', '.pch', '.o', '.a')]
        diagnostics = [self.write(directory / name) for name in
                       ('Model.fir', 'Model.sv', 'Model.anno.json', 'wave.vcd', 'compile.log',
                        'verilated/model.cpp', 'verilated/model.h', 'verilated/model.so')]
        outside = self.write('outside/evidence.o')
        (directory / 'linked').symlink_to(Path('outside').resolve(), target_is_directory=True)
        destination = Path('build/ci-results/group')
        complete_test(directory, destination, 'failed')
        self.assertTrue(all(not path.exists() for path in bulk))
        self.assertTrue(all(path.is_file() for path in diagnostics))
        self.assertTrue(outside.is_file())
        complete_test(directory, destination, 'failed')  # Idempotent.

    def test_fixture_cleanup_rejects_roots_peers_and_symlinked_targets(self):
        evidence = self.write('outside/evidence.gch')
        Path('test_run_dir').mkdir()
        Path('test_run_dir/link').symlink_to(Path('outside').resolve(), target_is_directory=True)
        for directory in ('test_run_dir', 'outside', 'test_run_dir/link', 'test_run_dir/link/nested'):
            with self.assertRaises(RuntimeError):
                complete_test(Path(directory), Path('build/results'), 'passed')
        self.assertTrue(evidence.is_file())

    def test_missing_failed_or_incomplete_reports_preserve_every_build_file(self):
        evidence = self.write('test_run_dir/test/verilated/VModel__pch.h.fast.gch')
        for content in (None, '<testsuite name="a.Spec" tests="1" failures="1"><testcase/></testsuite>',
                        '<testsuite name="a.Spec" tests="2"><testcase/></testsuite>'):
            if content is not None:
                self.suite_report(content)
            with self.assertRaises(RuntimeError):
                complete_suite('a.Spec', Path('build/ci-results/group'))
            self.assertEqual(evidence.read_text(), 'evidence')
            self.assertFalse(Path('build/ci-results/group/reports').exists())

    def test_measurements_include_allocated_categories_capacity_inodes_and_largest_directory(self):
        files = {category: self.write('test_run_dir/test/verilated/' + name) for category, name in (
            ('pch', 'VModel__pch.h.fast.gch'), ('objects', 'VModel.o'), ('cpp', 'VModel.cpp'),
            ('simulator_libraries', 'VModel__ALL.a'), ('rtl_firrtl', 'Model.sv'), ('waveforms', 'Model.vcd'))}
        measured = snapshot()
        self.assertGreater(measured['disk_available_bytes'], 0)
        self.assertGreater(measured['inodes_available'], 0)
        for category, path in files.items():
            self.assertEqual(measured['categories'][category], {'bytes': path.stat().st_blocks * 512, 'files': 1})
        self.assertEqual(measured['largest_directories'], [('test_run_dir/test', measured['simulation_bytes'])])

    def test_symlinks_are_not_followed_and_symlinked_output_roots_are_rejected(self):
        evidence = self.write('outside/evidence.txt')
        Path('test_run_dir').mkdir()
        Path('test_run_dir/link').symlink_to(Path('outside').resolve(), target_is_directory=True)
        self.assertEqual(snapshot()['simulation_bytes'], 0)
        cleanup()
        self.assertTrue(evidence.is_file())
        Path('test_run_dir').symlink_to(Path('outside').resolve(), target_is_directory=True)
        for action in (snapshot, cleanup, require_empty_outputs):
            with self.assertRaises(RuntimeError):
                action()
        self.assertTrue(evidence.is_file())

    def test_a_previous_failed_run_requires_evidence_to_be_moved_before_retrying(self):
        require_empty_outputs()
        evidence = self.write('test_run_dir/failed/compile.log')
        with self.assertRaisesRegex(RuntimeError, 'move it aside'):
            require_empty_outputs()
        self.assertTrue(evidence.is_file())

    def test_overlapping_ci_invocations_are_rejected_before_starting_sbt(self):
        Path('build').mkdir()
        with Path('build/ci-simulation.lock').open('w') as lock, \
                patch('sys.argv', ['run_scala', 'unit']), patch('ci.run_scala.subprocess.run') as sbt:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with self.assertRaises(BlockingIOError):
                run_scala()
            sbt.assert_not_called()

    def test_failed_sbt_archives_diagnostics_releases_bulk_and_does_not_claim_success(self):
        self.write('ci/scala-suites.json', json.dumps({'unit': [], 'model': ['a.Spec']}))

        def sbt(command, check):
            if command[-1] == 'ciDiscover':
                self.write('target/ci-suites.txt', 'a.Spec\n')
            else:
                self.write('test_run_dir/active/verilated/VModel__pch.h.fast.gch')
                self.suite_report('<testsuite name="a.Spec" tests="1" errors="1"><testcase/></testsuite>')
                raise subprocess.CalledProcessError(1, command)

        with patch('sys.argv', ['run_scala', 'model']), \
                patch('ci.run_scala.subprocess.run', side_effect=sbt), \
                patch('ci.check_references.check_model', return_value=1), \
                contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(subprocess.CalledProcessError):
                run_scala()
        self.assertFalse(Path('test_run_dir/active/verilated/VModel__pch.h.fast.gch').exists())
        self.assertTrue(Path('target/test-reports/TEST-a.Spec.xml').is_file())
        destination = Path('build/ci-results/model-ci_chain_int8-integer-p1')
        self.assertFalse((destination / 'counts.json').exists())
        self.assertTrue((destination / 'reports/TEST-a.Spec.xml').is_file())
        measurements = [json.loads(line) for line in (destination / 'disk-usage.jsonl').read_text().splitlines()]
        self.assertEqual(measurements[-1]['simulation_bytes'], 0)

    def test_failed_run_bulk_cleanup_and_full_retention_cover_all_simulator_roots(self):
        bulk = [self.write(root / 'case/model.gch') for root in
                (Path('test_run_dir'), Path('build/simulator-regression'))]
        diagnostics = [self.write(root / 'case/compile.log') for root in
                       (Path('test_run_dir'), Path('build/simulator-regression'))]
        self.suite_report('<testsuite name="a.Spec" tests="1" failures="1"><testcase/></testsuite>')
        destination = Path('build/results')
        with contextlib.redirect_stdout(io.StringIO()):
            complete_failed_run(destination, retain_all=True)
            self.assertTrue(all(path.is_file() for path in bulk + diagnostics))
            complete_failed_run(destination)
        self.assertTrue(all(not path.exists() for path in bulk))
        self.assertTrue(all(path.is_file() for path in diagnostics))
        self.assertTrue((destination / 'reports/TEST-a.Spec.xml').is_file())

    def test_interrupted_sbt_never_retires_potentially_active_builds(self):
        self.write('ci/scala-suites.json', json.dumps({'unit': [], 'model': ['a.Spec']}))

        def sbt(command, check):
            if command[-1] == 'ciDiscover':
                self.write('target/ci-suites.txt', 'a.Spec\n')
            else:
                self.write('test_run_dir/active/model.gch')
                raise KeyboardInterrupt

        with patch('sys.argv', ['run_scala', 'model']), \
                patch('ci.run_scala.subprocess.run', side_effect=sbt), \
                patch('ci.check_references.check_model', return_value=1), \
                contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(KeyboardInterrupt):
                run_scala()
        self.assertTrue(Path('test_run_dir/active/model.gch').is_file())

    def test_failed_report_archive_still_releases_bulk_and_preserves_original_report(self):
        bulk = self.write('test_run_dir/failed/model.gch')
        original = self.suite_report()
        with patch('ci.simulation_artifacts.shutil.copytree', side_effect=OSError(28, 'No space left on device')), \
                contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(OSError):
                complete_failed_run(Path('build/results'))
        self.assertFalse(bulk.exists())
        self.assertTrue(original.is_file())

    def test_disk_full_diagnostics_reach_console_without_masking_test_failure(self):
        output = io.StringIO()
        with patch.object(Path, 'open', side_effect=OSError(28, 'No space left on device')), \
                contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            report(Path('build/ci-results'), 'disk full')
        self.assertIn('inodes available=', output.getvalue())
        self.assertIn('No space left on device', output.getvalue())

    def test_model_coverage_checks_happen_before_build_retirement(self):
        evidence = self.write('test_run_dir/model/verilated/VModel__pch.h.fast.gch')
        for suite, count, message in [('generator.ModelReferenceTest', 1, 'every expanded model node'),
                                      ('top.ModelTopTest', 2, 'reference and inference-cycle test')]:
            Path('target/test-reports/TEST-generator.ModelReferenceTest.xml').unlink(missing_ok=True)
            self.write(f'target/test-reports/TEST-{suite}.xml',
                       f'<testsuite name="{suite}" tests="{count}">' + '<testcase/>' * count + '</testsuite>')
            with self.assertRaisesRegex(RuntimeError, message):
                complete_suite(suite, Path('build/ci-results/group'), model_nodes=2)
            self.assertTrue(evidence.is_file())
