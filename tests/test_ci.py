import contextlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import yaml

from ci.generate_models import generate
from ci.check_references import check_output, KNOWN_SOFTMAX
from ci.run_scala import check_discovery, check_reports, main as run_scala, select_suites


class CiTest(unittest.TestCase):
    def test_parallel_model_runs_forward_configuration_and_preserve_each_report(self):
        suites = ['generator.ModelReferenceTest', 'top.ModelTopTest']
        with tempfile.TemporaryDirectory() as tmp, contextlib.chdir(tmp), contextlib.redirect_stdout(io.StringIO()):
            Path('ci').mkdir()
            Path('ci/scala-suites.json').write_text(json.dumps({'unit': [], 'model': suites}))

            def sbt(command, check):
                self.assertTrue(check)
                self.assertIn(f'-Dparallelism={parallelism}', command)
                self.assertIn(f'-Dnn2hl.pipelining={pipelining}', command)
                self.assertNotIn('-Dparallelism=1', command)
                self.assertEqual(command[command.index('ciCheckDiscovery') + 1:], [
                    item for suite in suites for item in (f'testOnly {suite}', f'ciCompleteSuite {suite}')])
                from ci.simulation_artifacts import complete_suite
                destination = Path(next(flag.split('=', 1)[1] for flag in command
                                        if flag.startswith('-Dnn2hl.ciResults=')))
                for suite in suites:
                    reports = Path('target/test-reports')
                    reports.mkdir(parents=True, exist_ok=True)
                    cases = f'<testcase name="P={parallelism}"/>'
                    (reports / f'TEST-{suite}.xml').write_text(
                        f'<testsuite name="{suite}" tests="1">{cases}</testsuite>')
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
        self.assertEqual(set(workflow['jobs']), {"python-tests", "fixtures", "scala-tests", "scala", "models"})
        matrix = workflow['jobs']['scala-tests']
        inventory = json.loads(Path('ci/scala-suites.json').read_text())
        groups = [entry['group'] for entry in matrix['strategy']['matrix']['include']]
        self.assertEqual(set(groups), set(inventory) - {'model'})
        self.assertEqual(len(groups), len(set(groups)))
        self.assertTrue(all(inventory[group] for group in groups))
        for group, suite in (('parallel-execution', 'model.ParallelExecutionSpec'),
                             ('parallel-linear', 'model.ParallelLinearSpec')):
            self.assertEqual(select_suites(group, inventory), [suite])
            self.assertEqual(sum(inventory[name].count(suite) for name in groups), 1)
        self.assertNotIn('max-parallel', matrix['strategy'])
        self.assertEqual(matrix['strategy']['fail-fast'], 'false')
        self.assertEqual(matrix['needs'], 'fixtures')
        self.assertEqual(matrix['runs-on'], 'ubuntu-24.04')
        artifact_names = [step['with']['name'] for step in matrix['steps']
                          if step.get('uses', '').startswith('actions/upload-artifact@')]
        self.assertTrue(artifact_names)
        self.assertTrue(all('${{ matrix.group }}' in name for name in artifact_names))
        commands = '\n'.join(step.get('run', '') for step in matrix['steps'])
        self.assertIn('python -m ci.run_scala "$SCALA_GROUP"', commands)
        self.assertIn('tee "build/ci-results/$SCALA_GROUP.log"', commands)
        aggregate = workflow['jobs']['scala']
        self.assertEqual(aggregate['name'], 'Scala and Chisel unit/integration tests')
        self.assertEqual(aggregate['needs'], 'scala-tests')
        self.assertEqual(aggregate['if'], '${{ always() }}')
        self.assertIn('test "$SCALA_RESULT" = success', aggregate['steps'][0]['run'])
        model_commands = '\n'.join(step.get('run', '') for step in workflow['jobs']['models']['steps'])
        for p in (2, 4):
            self.assertIn(f'python -m ci.run_scala model --model ci_chain_int8 --source integer --parallelism {p}',
                          model_commands)
        for job in workflow['jobs'].values():
            self.assertNotIn('continue-on-error', job)
            for step in job['steps']:
                self.assertNotIn('continue-on-error', step)
                self.assertNotIn('make test-single', step.get('run', ''))

    def test_inventory_and_aggregate_selections_cover_every_suite_once(self):
        inventory = json.loads(Path('ci/scala-suites.json').read_text())
        unit = select_suites('unit', inventory)
        all_suites = select_suites('all', inventory)
        self.assertEqual(all_suites, unit + inventory['model'])
        self.assertTrue(set(unit).isdisjoint(inventory['model']))
        check_discovery(all_suites, inventory)
        for group, suites in inventory.items():
            self.assertEqual(select_suites(group, inventory), suites)
        with self.assertRaisesRegex(RuntimeError, 'Empty Scala test selection'):
            select_suites('empty', {'empty': []})

    def test_every_group_and_local_aggregate_runs_in_one_session_with_cleanup(self):
        inventory = json.loads(Path('ci/scala-suites.json').read_text())
        for group in (*inventory, 'unit', 'all'):
            with self.subTest(group=group), tempfile.TemporaryDirectory() as tmp, \
                    contextlib.chdir(tmp), contextlib.redirect_stdout(io.StringIO()):
                Path('ci').mkdir()
                Path('ci/scala-suites.json').write_text(json.dumps(inventory))
                for fixture in ('simple_mnist_int8', 'tiny_conv_int8', 'shared_conv_int8', 'channel_address_int8'):
                    path = Path('src/test/resources/models') / fixture / 'model.json'
                    path.parent.mkdir(parents=True)
                    path.write_text('{}')
                selected = select_suites(group, inventory)

                def sbt(command, check):
                    from ci.simulation_artifacts import complete_suite
                    self.assertTrue(check)
                    self.assertIn('-Dsimulator=verilator', command)
                    self.assertIn('-Dnn2hl.verify=true', command)
                    self.assertIn('-Dtests=2', command)
                    self.assertIn('-DrequantizeFractionalBits=32', command)
                    self.assertIn('-DsoftmaxFractionalBits=24', command)
                    self.assertEqual(command[command.index('ciCheckDiscovery') + 1:], [
                        item for suite in selected for item in (f'testOnly {suite}', f'ciCompleteSuite {suite}')])
                    Path('target').mkdir()
                    Path('target/ci-suites.txt').write_text('\n'.join(
                        suite for suites in inventory.values() for suite in suites))
                    # Exercise the Python half of the sbt discovery gate before reports.
                    with patch('sys.argv', ['run_scala', 'check-discovery']):
                        run_scala()
                    destination = Path(next(flag.split('=', 1)[1] for flag in command
                                            if flag.startswith('-Dnn2hl.ciResults=')))
                    for suite in selected:
                        reports = Path('target/test-reports')
                        reports.mkdir(exist_ok=True)
                        (reports / f'TEST-{suite}.xml').write_text(
                            f'<testsuite name="{suite}" tests="1"><testcase/></testsuite>')
                        native = Path('test_run_dir/case/verilated')
                        native.mkdir(parents=True)
                        (native / 'model.gch').write_text('rebuildable bulk')
                        complete_suite(suite, destination, model_nodes=1)
                        self.assertFalse(Path('test_run_dir').exists())

                with patch('sys.argv', ['run_scala', group]), \
                        patch('ci.run_scala.subprocess.run', side_effect=sbt) as session, \
                        patch('ci.check_references.check_model', return_value=1) as check_model:
                    run_scala()
                session.assert_called_once()
                self.assertEqual(check_model.call_count, int(group in ('model', 'all')))
                destination = Path('build/ci-results') / f'{group}-ci_chain_int8-integer-p1'
                self.assertEqual(json.loads((destination / 'counts.json').read_text()),
                                 {suite: 1 for suite in selected})
                measurements = [json.loads(line) for line in (destination / 'disk-usage.jsonl').read_text().splitlines()]
                self.assertEqual(measurements[-1]['simulation_bytes'], 0)

    def test_discovery_gate_rejects_drift_before_starting_another_session(self):
        with tempfile.TemporaryDirectory() as tmp, contextlib.chdir(tmp):
            Path('ci').mkdir()
            Path('ci/scala-suites.json').write_text(json.dumps({'operators': ['a.Spec'], 'model': ['b.Spec']}))
            Path('target').mkdir()
            Path('target/ci-suites.txt').write_text('a.Spec\nunclassified.Spec\n')
            with patch('sys.argv', ['run_scala', 'check-discovery']), \
                    patch('ci.run_scala.subprocess.run') as sbt:
                with self.assertRaisesRegex(RuntimeError, 'inventory drift'):
                    run_scala()
            sbt.assert_not_called()

    def test_aggregate_requires_success_and_shell_pipelines_propagate_failure(self):
        workflow = yaml.load(Path('.github/workflows/tests.yml').read_text(), Loader=yaml.BaseLoader)
        command = workflow['jobs']['scala']['steps'][0]['run']
        for result in ('success', 'failure', 'cancelled', 'skipped'):
            with self.subTest(result=result):
                outcome = subprocess.run(['bash', '--noprofile', '--norc', '-e', '-o', 'pipefail', '-c', command],
                                         env={'SCALA_RESULT': result}, capture_output=True)
                self.assertEqual(outcome.returncode == 0, result == 'success')
        outcome = subprocess.run(['bash', '--noprofile', '--norc', '-e', '-o', 'pipefail', '-c',
                                  'exit 7 | tee /dev/null'], capture_output=True)
        self.assertEqual(outcome.returncode, 7)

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
