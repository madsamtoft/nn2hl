import contextlib
import io
from pathlib import Path
import shutil
import tempfile
import unittest

import yaml

from ci.generate_models import generate
from ci.check_references import check_output, KNOWN_SOFTMAX
from ci.run_scala import check_discovery, check_reports


class CiTest(unittest.TestCase):
    def test_triggers_and_all_required_stages(self):
        workflow = yaml.load(Path('.github/workflows/tests.yml').read_text(), Loader=yaml.BaseLoader)
        self.assertEqual(workflow['on']['push']['branches'], ['main'])
        self.assertEqual(workflow['on']['pull_request']['branches'], ['main'])
        self.assertIn('workflow_dispatch', workflow['on'])
        self.assertEqual(set(workflow['jobs']), {'python', 'scala', 'models'})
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
