import contextlib
import io
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import yaml

from ci.generate_models import generate
from ci.check_references import check_output, KNOWN_SOFTMAX
from ci.run_scala import check_discovery, check_reports, main as run_scala


class CiTest(unittest.TestCase):
    def test_parallel_model_runs_forward_configuration_and_preserve_each_report(self):
        suites = ['generator.ModelReferenceTest', 'top.ModelTopTest']
        import json
        with tempfile.TemporaryDirectory() as tmp, contextlib.chdir(tmp), contextlib.redirect_stdout(io.StringIO()):
            Path('ci').mkdir()
            Path('ci/scala-suites.json').write_text(json.dumps({'unit': [], 'model': suites}))

            def sbt(command, check):
                self.assertTrue(check)
                self.assertIn(f'-Dparallelism={parallelism}', command)
                self.assertIn(f'-Dnn2hl.pipelining={pipelining}', command)
                self.assertNotIn('-Dparallelism=1', command)
                if command[-1] == 'ciDiscover':
                    Path('target').mkdir(exist_ok=True)
                    Path('target/ci-suites.txt').write_text('\n'.join(suites))
                else:
                    from ci.simulation_artifacts import complete_suite
                    destination = Path(next(flag.split('=', 1)[1] for flag in command
                                            if flag.startswith('-Dnn2hl.ciResults=')))
                    actual_commands = [item for item in command if item.startswith(('testOnly ', 'ciCompleteSuite '))]
                    self.assertEqual(actual_commands, [item for suite in suites for item in
                                     (f'testOnly {suite}', f'ciCompleteSuite {suite}')])
                    for suite in suites:
                        reports = Path('target/test-reports')
                        reports.mkdir(exist_ok=True)
                        count = 1
                        cases = f'<testcase name="P={parallelism}"/>' * count
                        (reports / f'TEST-{suite}.xml').write_text(
                            f'<testsuite name="{suite}" tests="{count}">{cases}</testsuite>')
                        complete_suite(suite, destination)

            for parallelism, pipelining in ((2, '0'), (4, '0'), (4, '1')):
                with patch('sys.argv', ['run_scala', 'model', '--parallelism', str(parallelism), '--pipelining', pipelining]), \
                     patch('ci.run_scala.subprocess.run', side_effect=sbt), \
                     patch('ci.check_references.check_model', return_value=1):
                    run_scala()
            for parallelism, pipelining in ((2, '0'), (4, '0'), (4, '1')):
                suffix = '-pipeline' if pipelining == '1' else ''
                report = Path(f'build/ci-results/model-ci_chain_int8-integer-p{parallelism}{suffix}/reports/TEST-top.ModelTopTest.xml')
                self.assertIn(f'P={parallelism}', report.read_text())

    def test_model_reports_require_the_reference_and_cycle_test(self):
        suites = ['generator.ModelReferenceTest', 'top.ModelTopTest']
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
            reports = Path(tmp)
            for suite in suites:
                (reports / f'TEST-{suite}.xml').write_text(
                    f'<testsuite name="{suite}" tests="1"><testcase/></testsuite>')
            self.assertEqual(check_reports(reports, suites, model_nodes=1)['top.ModelTopTest'], 1)
            (reports / 'TEST-top.ModelTopTest.xml').write_text(
                '<testsuite name="top.ModelTopTest" tests="2"><testcase/><testcase/></testsuite>')
            with self.assertRaisesRegex(RuntimeError, 'reference and inference-cycle test'):
                check_reports(reports, suites, model_nodes=1)
            (reports / 'TEST-top.ModelTopTest.xml').unlink()
            with self.assertRaisesRegex(RuntimeError, 'did not all run'):
                check_reports(reports, suites, model_nodes=1)

    def test_triggers_and_all_required_stages(self):
        workflow = yaml.load(Path('.github/workflows/tests.yml').read_text(), Loader=yaml.BaseLoader)
        self.assertEqual(workflow['on']['push']['branches'], ['main'])
        self.assertEqual(workflow['on']['pull_request']['branches'], ['main'])
        self.assertIn('workflow_dispatch', workflow['on'])
        self.assertEqual(set(workflow['jobs']), {"python-tests", "fixtures", "scala", "models"})
        model_commands = '\n'.join(step.get('run', '') for step in workflow['jobs']['models']['steps'])
        for p in (2, 4):
            self.assertIn(f'python -m ci.run_scala model --model ci_chain_int8 --source integer --parallelism {p}',
                          model_commands)
        for job in workflow['jobs'].values():
            for step in job['steps']:
                self.assertNotIn('continue-on-error', step)
                self.assertNotIn('make test-single', step.get('run', ''))

    def test_discovery_drift_and_duplicate_suite_membership_fail(self):
        inventory = {'unit': ['a.Test'], 'model': ['b.Test']}
        check_discovery(['a.Test', 'b.Test'], inventory)
        for discovered in ([], ['a.Test'], ['a.Test', 'b.Test', 'new.Test']):
            with self.assertRaises(RuntimeError):
                check_discovery(discovered, inventory)
        with self.assertRaises(RuntimeError):
            check_discovery(['a.Test'], {'unit': ['a.Test'], 'model': ['a.Test']})

    def test_missing_empty_skipped_and_failed_reports_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            with self.assertRaises(RuntimeError):
                check_reports(directory, ['a.Test'])
            path = directory / 'TEST-a.Test.xml'
            for tests, failed, skipped, cases in ((0, 0, 0, ''), (1, 1, 0, '<testcase/>'),
                                                 (1, 0, 1, '<testcase/>'), (2, 0, 0, '<testcase/>')):
                path.write_text(f'<testsuite name="a.Test" tests="{tests}" failures="{failed}" skipped="{skipped}">{cases}</testsuite>')
                with self.assertRaises(RuntimeError):
                    check_reports(directory, ['a.Test'])
            path.write_text('<testsuite name="a.Test" tests="1"><testcase/></testsuite>')
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(check_reports(directory, ['a.Test']), {'a.Test': 1})
            with self.assertRaises(RuntimeError):
                check_reports(directory, ['missing.Test'])

    def test_fixture_generation_is_independent_of_local_artifacts_and_repeatable(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
            root = Path(tmp)
            generate(root, references=False)
            first = {str(p.relative_to(root)): p.read_bytes() for p in root.rglob('*') if p.is_file()}
            shutil.rmtree(root / 'build')
            shutil.rmtree(root / 'artifacts')
            shutil.rmtree(root / 'src')
            generate(root, references=False)
            second = {str(p.relative_to(root)): p.read_bytes() for p in root.rglob('*') if p.is_file()}
            self.assertEqual(first, second)
            self.assertEqual(len(list((root / 'src/test/resources/models').glob('*/model.json'))), 4)

    def test_compatibility_entry_points_delegate_to_current_implementations(self):
        from training import extract, inspect_onnx
        from extract import cli, inspect
        self.assertIs(extract.main, cli.main)
        self.assertIs(inspect_onnx.main, inspect.main)

    def test_expected_numerical_difference_does_not_allow_other_mismatches(self):
        for source in ('integer', 'onnx'):
            for index, values in enumerate(KNOWN_SOFTMAX[source]):
                output = ''.join(f'{x:02X}\n' for x in values).encode()
                check_output('ci_softmax_int8', source, index, output, b'')
                for position in range(len(values)):
                    changed = values.copy()
                    changed[position] += 1
                    with self.assertRaises(RuntimeError):
                        check_output('ci_softmax_int8', source, index,
                                     ''.join(f'{x:02X}\n' for x in changed).encode(), b'')
        with self.assertRaises(RuntimeError):
            check_output('ci_chain_int8', 'onnx', 0, b'00\n', b'01\n')
